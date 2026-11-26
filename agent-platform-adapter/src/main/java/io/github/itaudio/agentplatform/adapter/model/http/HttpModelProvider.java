package io.github.itaudio.agentplatform.adapter.model.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP 模型提供方 —— 模型层的<b>生产实现</b>（OpenAI 兼容协议）。
 *
 * <p><b>为什么用 JDK 的 {@link HttpClient} 而不是厂商 SDK</b>：
 * OpenAI 兼容协议已被多家服务实现，
 * 用 JDK 内置 HTTP 客户端意味着「换厂商只换一个基址」，
 * 不引入庞大 SDK，也不让厂商类型出现在平台签名上。
 *
 * <p><b>协议形态</b>：
 * 请求为 {@code POST {基址}/chat/completions}，
 * 请求体形如
 * <pre>{@code
 * {
 *   "model": "...",
 *   "messages": [{"role": "system", "content": "..."}, {"role": "user", "content": "..."}],
 *   "stream": false
 * }
 * }</pre>
 * 响应体中 {@code choices[0].message.content} 为输出文本，
 * {@code choices[0].finish_reason} 为结束原因，
 * {@code usage.prompt_tokens} / {@code usage.completion_tokens} 为 token 用量。
 *
 * <p><b>token 用量必须如实读出</b>：
 * 用量非零时不得丢弃为 0 —— 成本计量、限流与配额都依赖它。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpModelProvider implements ModelProviderPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MODEL_PROVIDER_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = "model.provider";

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /** 默认可用性探测超时 —— 探测必须比补全快得多，否则装配期会被拖住。 */
    public static final Duration DEFAULT_PROBE_TIMEOUT = Duration.ofSeconds(3);

    /** 补全接口基址 —— 形如 {@code http://host:port/v1/chat/completions}。 */
    private final URI endpoint;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String apiKey;

    /** 默认模型标识 —— 请求未指定模型时使用。 */
    private final String defaultModelKey;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 单次补全请求超时。 */
    private final Duration requestTimeout;

    /**
     * 创建 HTTP 模型提供方。
     *
     * @param endpoint 补全接口基址；不可为 {@code null}
     * @param apiKey   访问凭据；为空表示不需要凭据
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpModelProvider(String endpoint, String apiKey) {
        this(endpoint, apiKey, "default", DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 创建 HTTP 模型提供方。
     *
     * @param endpoint       补全接口基址；不可为 {@code null}
     * @param apiKey         访问凭据；为空表示不需要凭据
     * @param defaultModelKey 默认模型标识；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpModelProvider(String endpoint, String apiKey, String defaultModelKey) {
        this(endpoint, apiKey, defaultModelKey, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 创建 HTTP 模型提供方。
     *
     * @param endpoint        补全接口基址；不可为 {@code null}
     * @param apiKey          访问凭据；为空表示不需要凭据
     * @param defaultModelKey 默认模型标识；不可为空白
     * @param requestTimeout  单次补全请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpModelProvider(
            String endpoint,
            String apiKey,
            String defaultModelKey,
            Duration requestTimeout) {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("补全接口基址不能为空");
        }
        if (defaultModelKey == null || defaultModelKey.isBlank()) {
            throw new IllegalArgumentException("默认模型标识不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        this.endpoint = URI.create(endpoint.trim());
        this.apiKey = apiKey;
        this.defaultModelKey = defaultModelKey.trim();
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(DEFAULT_PROBE_TIMEOUT)
                .build();
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public boolean available() {
        // 可用性判定用「服务端能否应答」这一可验证事实 ——
        // 只检查基址格式或凭据是否为空，都无法说明服务真的在。
        //
        // 探测用 GET 而不是 POST ——
        // 补全接口是 POST 语义，用 POST 探测等于每次探测都可能产生一次计费调用；
        // GET 打到同一个地址，服务端多半回 405「方法不允许」，
        // 而 405 恰恰证明「服务是活的，只是不接受这个方法」。
        // 这与「<500 即视为可达」的判据一致，却不碰计费路径。
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                    .timeout(DEFAULT_PROBE_TIMEOUT)
                    .header("Accept", "application/json")
                    .GET();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString());
            // 服务端有应答即视为可达 ——
            // 4xx 说明「服务在，只是这个请求不被接受」，
            // 那恰恰证明服务是活的；而连接失败才说明服务不可达。
            return response.statusCode() < 500;
        } catch (IOException exception) {
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override
    public ModelResponse complete(ModelRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("补全请求不能为空");
        }
        String body = encodeRequest(request);
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isBlank()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpRequest httpRequest = builder.build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new ModelProviderException(
                    "模型提供方 " + id() + " 调用模型 " + request.modelKey() + " 失败: "
                            + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ModelProviderException(
                    "模型提供方 " + id() + " 调用模型 " + request.modelKey() + " 被中断", exception);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new ModelProviderException(
                    "模型提供方 " + id() + " 调用模型 " + request.modelKey() + " 失败: 服务端返回状态码 "
                            + response.statusCode() + "，响应体: " + response.body());
        }
        return decodeResponse(response.body(), request);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                PROVIDER, id(),
                SUPPORTS_STREAMING, "false"));
    }

    /**
     * 把补全请求编码为 OpenAI 兼容的请求体。
     *
     * @param request 补全请求
     * @return 请求体 JSON 文本
     */
    private String encodeRequest(ModelRequest request) {
        StringBuilder builder = new StringBuilder("{");
        builder.append("\"model\":\"").append(escapeJson(modelOf(request))).append("\",");
        builder.append("\"messages\":[");
        if (!request.systemPrompt().isEmpty()) {
            builder.append("{\"role\":\"system\",\"content\":\"")
                    .append(escapeJson(request.systemPrompt()))
                    .append("\"},");
        }
        builder.append("{\"role\":\"user\",\"content\":\"")
                .append(escapeJson(request.userPrompt()))
                .append("\"}");
        builder.append("],\"stream\":false");
        builder.append('}');
        return builder.toString();
    }

    /**
     * 决定本次调用使用的模型标识。
     *
     * @param request 补全请求
     * @return 模型标识
     */
    private String modelOf(ModelRequest request) {
        Object declared = request.options().get("model");
        if (declared == null || String.valueOf(declared).isBlank()) {
            return defaultModelKey;
        }
        return String.valueOf(declared).trim();
    }

    /**
     * 从 OpenAI 兼容的响应体中读出文本、结束原因与 token 用量。
     *
     * @param body    响应体 JSON 文本
     * @param request 原始请求（用于错误定位）
     * @return 补全响应
     * @throws ModelProviderException 响应体格式非法时抛出
     */
    private ModelResponse decodeResponse(String body, ModelRequest request) {
        // 输出文本必须限定在 choices[0].message 内读取 ——
        // 整篇扫描取「第一个 content」会在带工具调用的响应里取错值：
        // 工具参数里出现一个 "content" 字段，就会被当成模型输出。
        String choice = firstChoice(body);
        String text = readString(choice, "content");
        if (text == null) {
            throw new ModelProviderException(
                    "模型提供方 " + id() + " 的响应体缺少输出文本: " + body);
        }
        String finishReason = readString(choice, "finish_reason");
        int inputTokens = readInt(body, "prompt_tokens");
        int outputTokens = readInt(body, "completion_tokens");
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("statusCode", 200);
        return new ModelResponse(text, inputTokens, outputTokens, finishReason, metadata);
    }

    /**
     * 取出 {@code choices} 数组中的第一个元素的 JSON 片段。
     *
     * <p><b>为什么必须限定取值范围</b>：
     * OpenAI 兼容响应里，{@code content} 可能出现在多处 ——
     * {@code choices[0].message.content} 是模型输出，
     * 而工具调用参数里也可能有 {@code content} 字段。
     * 整篇扫描取「第一个 content」会把工具参数当成模型回答，
     * 而且这种错误<b>不会报错</b> —— 答案里会安静地出现一段参数文本。
     *
     * <p><b>为什么用括号配对而不是正则</b>：
     * 响应体里的字符串值可能含花括号与方括号（如代码片段、JSON 参数），
     * 正则无法可靠配平；按字符计数并跳过字符串字面量才配得准。
     *
     * @param body 响应体 JSON 文本
     * @return 第一个 choice 的 JSON 片段；未找到时返回整篇响应体（交由后续按「顶层字段」读取）
     */
    private static String firstChoice(String body) {
        int choicesIndex = body.indexOf("\"choices\"");
        if (choicesIndex < 0) {
            return body;
        }
        int arrayStart = body.indexOf('[', choicesIndex);
        if (arrayStart < 0) {
            return body;
        }
        int arrayEnd = matchingBracket(body, arrayStart, '[', ']');
        if (arrayEnd < 0) {
            return body;
        }
        String choicesArray = body.substring(arrayStart + 1, arrayEnd);
        int objectStart = choicesArray.indexOf('{');
        if (objectStart < 0) {
            return body;
        }
        int objectEnd = matchingBracket(choicesArray, objectStart, '{', '}');
        if (objectEnd < 0) {
            return body;
        }
        return choicesArray.substring(objectStart, objectEnd + 1);
    }

    /**
     * 从 {@code openIndex} 处开始，找到与之配平的闭合括号位置。
     *
     * <p><b>为什么要跳过字符串字面量</b>：
     * 字符串里出现的括号不参与配平 ——
     * 响应内容里含一段 JSON 代码时，若不跳过，配平位置会算错，
     * 取出的片段就会在半途截断。
     *
     * @param text        文本
     * @param openIndex   开括号位置
     * @param openBracket 开括号字符
     * @param closeBracket 闭括号字符
     * @return 闭合括号位置；未配平时返回 {@code -1}
     */
    private static int matchingBracket(
            String text, int openIndex, char openBracket, char closeBracket) {
        int depth = 0;
        boolean insideString = false;
        boolean escaped = false;
        for (int index = openIndex; index < text.length(); index++) {
            char character = text.charAt(index);
            if (insideString) {
                if (escaped) {
                    escaped = false;
                } else if (character == '\\') {
                    escaped = true;
                } else if (character == '"') {
                    insideString = false;
                }
                continue;
            }
            if (character == '"') {
                insideString = true;
            } else if (character == openBracket) {
                depth++;
            } else if (character == closeBracket) {
                depth--;
                if (depth == 0) {
                    return index;
                }
            }
        }
        return -1;
    }

    /**
     * 从 JSON 文本中读出第一个指定键的字符串值。
     *
     * <p><b>为什么用轻量扫描而不是引入 JSON 库</b>：
     * 契约测试要求「真实 HTTP 往返」，
     * 解析却只要取几个标量字段 ——
     * 引入 JSON 库会让 adapter 的依赖面扩大，
     * 且平台的公开签名里仍不该出现第三方类型。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 字符串值；未找到时返回 {@code null}
     */
    private static String readString(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int quoteStart = json.indexOf('"', colonIndex);
        if (quoteStart < 0) {
            return null;
        }
        StringBuilder value = new StringBuilder();
        for (int index = quoteStart + 1; index < json.length(); index++) {
            char character = json.charAt(index);
            if (character == '\\' && index + 1 < json.length()) {
                value.append(json.charAt(index + 1));
                index++;
                continue;
            }
            if (character == '"') {
                return value.toString();
            }
            value.append(character);
        }
        return null;
    }

    /**
     * 从 JSON 文本中读出第一个指定键的整数值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 整数值；未找到时返回 {@code 0}
     */
    private static int readInt(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return 0;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return 0;
        }
        int valueStart = colonIndex + 1;
        while (valueStart < json.length() && Character.isWhitespace(json.charAt(valueStart))) {
            valueStart++;
        }
        int valueEnd = valueStart;
        while (valueEnd < json.length() && Character.isDigit(json.charAt(valueEnd))) {
            valueEnd++;
        }
        if (valueEnd == valueStart) {
            return 0;
        }
        try {
            return Integer.parseInt(json.substring(valueStart, valueEnd));
        } catch (NumberFormatException exception) {
            return 0;
        }
    }

    /**
     * 转义 JSON 字符串内容。
     *
     * @param raw 原始文本
     * @return 转义后的文本（不含首尾引号）
     */
    private static String escapeJson(String raw) {
        StringBuilder escaped = new StringBuilder(raw.length());
        for (int index = 0; index < raw.length(); index++) {
            char character = raw.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> escaped.append(character);
            }
        }
        return escaped.toString();
    }
}
