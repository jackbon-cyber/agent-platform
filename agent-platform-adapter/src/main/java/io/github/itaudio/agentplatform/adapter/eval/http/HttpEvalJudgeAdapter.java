package io.github.itaudio.agentplatform.adapter.eval.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * HTTP 评估判定器适配器 —— 评估判定器端口的<b>生产实现</b>。
 *
 * <p><b>为什么判定走外部服务</b>：
 * 「语义相似度」「模型评审」这类判定本质上是<b>模型能力</b>，
 * 规则实现不了 ——
 * 降级实现能做的只有精确匹配与包含匹配，
 * 而生产环境需要的是真正的语义判定。
 * 本实现把判定委托给外部评审服务。
 *
 * <p><b>协议形态</b>：
 * {@code POST {基址}/judge}，请求体
 * {@code {"sampleId":"...","input":"...","expected":"...","actual":"..."}}，
 * 响应体
 * {@code {"metric":"semanticSimilarity","score":0.86,"reason":"...","passed":true}}。
 *
 * <p><b>失败即拒绝，而不是「判定为 0 分」</b>：
 * 判定服务不可用时抛异常而非返回 0 分 ——
 * 0 分是一个<b>合法的判定结论</b>（「完全不匹配」），
 * 而服务不可用是<b>没有结论</b>。
 * 两者混同会让「评审服务挂了」看起来像「模型答得一塌糊涂」，
 * 排障方向完全跑偏。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpEvalJudgeAdapter implements EvalJudgePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EVAL_JUDGE_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = EvalJudgePort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(30);

    /** 默认指标名 —— 外部服务未返回指标时使用。 */
    public static final String DEFAULT_METRIC = "semanticSimilarity";

    /** 评审服务基址。 */
    private final URI baseUri;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String accessToken;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /**
     * 以基址构造。
     *
     * @param baseUri 评审服务基址；不可为 {@code null}
     */
    public HttpEvalJudgeAdapter(String baseUri) {
        this(baseUri, null, DEFAULT_REQUEST_TIMEOUT);
    }

    /**
     * 以基址、凭据与超时构造。
     *
     * @param baseUri        评审服务基址；不可为 {@code null}
     * @param accessToken    访问凭据；为空表示不需要凭据
     * @param requestTimeout 单次请求超时；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpEvalJudgeAdapter(
            String baseUri, String accessToken, Duration requestTimeout) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("评审服务基址不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        this.baseUri = URI.create(baseUri.trim());
        this.accessToken = accessToken;
        this.requestTimeout = requestTimeout;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .build();
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    @Override
    public JudgeResult judge(EvalDatasetPort.EvalSample sample, String actual) {
        if (sample == null) {
            throw new IllegalArgumentException("评估样本不能为空");
        }
        if (actual == null) {
            throw new IllegalArgumentException("实际产出不能为空");
        }
        String body = encodeRequest(sample, actual);
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve("/judge"))
                .timeout(requestTimeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("Authorization", "Bearer " + accessToken);
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new EvalJudgeException(
                    "评估判定器 " + id() + " 调用评审服务失败: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new EvalJudgeException(
                    "评估判定器 " + id() + " 调用评审服务被中断", exception);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new EvalJudgeException(
                    "评估判定器 " + id() + " 调用评审服务失败: 服务端返回状态码 "
                            + response.statusCode() + "，响应体: " + response.body());
        }
        return decodeResponse(response.body());
    }

    @Override
    public List<String> supportedMetrics() {
        return List.of(DEFAULT_METRIC);
    }

    /**
     * 把判定请求编码为 JSON。
     *
     * @param sample 评估样本
     * @param actual 实际产出
     * @return 请求体 JSON 文本
     */
    private static String encodeRequest(EvalDatasetPort.EvalSample sample, String actual) {
        return "{\"sampleId\":\"" + escapeJson(sample.sampleId()) + "\""
                + ",\"input\":\"" + escapeJson(sample.input()) + "\""
                + ",\"expected\":\"" + escapeJson(sample.expected()) + "\""
                + ",\"actual\":\"" + escapeJson(actual) + "\"}";
    }

    /**
     * 解析评审服务的响应体。
     *
     * @param body 响应体 JSON 文本
     * @return 判定结果
     * @throws EvalJudgeException 响应体格式非法时抛出
     */
    private static JudgeResult decodeResponse(String body) {
        String metric = readString(body, "metric");
        String reason = readString(body, "reason");
        Double score = readDouble(body, "score");
        Boolean passed = readBoolean(body, "passed");
        if (score == null) {
            throw new EvalJudgeException("评审服务响应缺少 score 字段: " + body);
        }
        return new JudgeResult(
                metric == null || metric.isBlank() ? DEFAULT_METRIC : metric,
                score,
                reason == null || reason.isBlank() ? "评审服务未给出理由" : reason,
                passed != null && passed);
    }

    /**
     * 把相对路径解析为绝对地址。
     *
     * @param path 相对路径
     * @return 绝对地址
     */
    private URI resolve(String path) {
        String base = baseUri.toString();
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + path);
    }

    /**
     * 从 JSON 文本中读出第一个指定键的字符串值。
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
     * 从 JSON 文本中读出第一个指定键的数值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 数值；未找到时返回 {@code null}
     */
    private static Double readDouble(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int valueStart = colonIndex + 1;
        while (valueStart < json.length() && Character.isWhitespace(json.charAt(valueStart))) {
            valueStart++;
        }
        int valueEnd = valueStart;
        while (valueEnd < json.length()
                && (Character.isDigit(json.charAt(valueEnd)) || json.charAt(valueEnd) == '.')) {
            valueEnd++;
        }
        if (valueEnd == valueStart) {
            return null;
        }
        try {
            return Double.parseDouble(json.substring(valueStart, valueEnd));
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    /**
     * 从 JSON 文本中读出第一个指定键的布尔值。
     *
     * @param json JSON 文本
     * @param key  键名
     * @return 布尔值；未找到时返回 {@code null}
     */
    private static Boolean readBoolean(String json, String key) {
        String marker = "\"" + key + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int colonIndex = json.indexOf(':', keyIndex + marker.length());
        if (colonIndex < 0) {
            return null;
        }
        int valueStart = colonIndex + 1;
        while (valueStart < json.length() && Character.isWhitespace(json.charAt(valueStart))) {
            valueStart++;
        }
        if (json.startsWith("true", valueStart)) {
            return Boolean.TRUE;
        }
        if (json.startsWith("false", valueStart)) {
            return Boolean.FALSE;
        }
        return null;
    }

    /**
     * 转义 JSON 字符串内容。
     *
     * @param raw 原始文本
     * @return 转义后的文本（不含首尾引号）
     */
    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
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
