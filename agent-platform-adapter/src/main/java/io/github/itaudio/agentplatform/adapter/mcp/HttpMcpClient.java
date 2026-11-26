package io.github.itaudio.agentplatform.adapter.mcp;

import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 基于 JSON-RPC over HTTP 的 MCP 客户端实现。
 *
 * <p><b>不引入 MCP Java SDK</b>：MCP 协议的核心是 JSON-RPC 2.0 over HTTP，
 * 用 JDK 内置的 {@link HttpClient} 即可完整承载，
 * 无需引入庞大的 SDK 依赖树 —— 也就没有「SDK 升级牵动全平台」的负担。
 *
 * <p><b>支持两种传输方式</b>：spec 要求「平台 SHALL 支持至少两种传输方式」。
 * 本实现覆盖：
 * <ul>
 *   <li>{@link McpTransport#STREAMABLE_HTTP} —— 单次 POST 承载一个 JSON-RPC 消息，
 *       响应体为 JSON 或 JSON-RPC 消息流；</li>
 *   <li>{@link McpTransport#SSE} —— POST 发起后，服务端以
 *       {@code text/event-stream} 帧下发响应；本实现按 SSE 帧解析出首个
 *       {@code data:} 负载作为 JSON-RPC 响应。</li>
 * </ul>
 *
 * <p><b>SSE 形态的限制</b>（务必知悉）：
 * 当前仅覆盖「<b>POST 后响应体为事件帧序列</b>」形态；
 * 标准 MCP SSE 的「<b>先 GET 建立长连接、再经该连接推送</b>」形态
 * <b>未实现</b>。选择该形态的服务器需要能接受 POST 请求并以事件帧流回应，
 * 否则握手会失败（而不是「连上了但收不到消息」——
 * 失败点在握手阶段，消息明确）。
 *
 * <p><b>命名空间前缀在此落地</b>：工具注册名 = 命名空间前缀 + 原始工具名 ——
 * 「注册名与调用名必然一致」由此在实现层得到保证。
 *
 * <p><b>连接在 {@link #connect(McpServerSpec)} 建立</b>：完成
 * {@code initialize} 与 {@code notifications/initialized} 握手后才算连上 ——
 * 握手失败即抛异常，由能力按「必需 / 非必需」处置。
 *
 * <p><b>超时真实生效</b>：连接超时取 {@code initializationTimeoutMillis}，
 * 单次请求超时取 {@code timeoutMillis} —— 两个配置键都落到真实的 HTTP 超时上。
 */
public final class HttpMcpClient implements McpClient {

    /** 服务器名称。 */
    private final String serverName;

    /** JSON 编解码器。 */
    private final McpJsonCodec codec;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 请求标识自增器。 */
    private final AtomicLong requestIds = new AtomicLong();

    /** 当前服务器声明；未连接时为 {@code null}。 */
    private volatile McpServerSpec spec;

    /** 单次请求超时。 */
    private volatile Duration requestTimeout = Duration.ofSeconds(30);

    /** 已连接标志。 */
    private volatile boolean connected;

    /** 已缓存的工具清单。 */
    private volatile List<McpToolDescriptor> cachedTools = List.of();

    /**
     * 以默认编解码器创建。
     *
     * @param serverName 服务器名称；不可为空白
     */
    public HttpMcpClient(String serverName) {
        this(serverName, new JacksonMcpJsonCodec());
    }

    /**
     * 以指定编解码器创建。
     *
     * @param serverName 服务器名称；不可为空白
     * @param codec      JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpMcpClient(String serverName, McpJsonCodec codec) {
        if (serverName == null || serverName.isBlank()) {
            throw new IllegalArgumentException("MCP 服务器名称不能为空");
        }
        if (codec == null) {
            throw new IllegalArgumentException("MCP JSON 编解码器不能为空");
        }
        this.serverName = serverName;
        this.codec = codec;
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String serverName() {
        return serverName;
    }

    @Override
    public void connect(McpServerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("MCP 服务器声明不能为空");
        }
        this.spec = spec;
        this.requestTimeout = spec.timeoutMillis() == null
                ? Duration.ofSeconds(30)
                : Duration.ofMillis(spec.timeoutMillis());
        Duration initializationTimeout = spec.initializationTimeoutMillis() == null
                ? Duration.ofSeconds(10)
                : Duration.ofMillis(spec.initializationTimeoutMillis());

        try {
            // ① 初始化握手 —— 协议版本协商与能力协商。
            Map<String, Object> initializeParams = new LinkedHashMap<>();
            initializeParams.put("protocolVersion", "2025-06-18");
            initializeParams.put("capabilities", Map.of());
            initializeParams.put("clientInfo", Map.of("name", "agent-platform", "version", "0.1.0"));
            post(spec, codec.encodeRequest(
                            requestIds.incrementAndGet(), "initialize", initializeParams),
                    initializationTimeout, "初始化");

            // ② 初始化完成通知 —— 无响应，失败不致命（部分服务器不实现）。
            notifyInitialized(spec);

            this.connected = true;
            this.cachedTools = fetchTools(spec);
        } catch (RuntimeException failure) {
            this.connected = false;
            throw new McpClientException(
                    "MCP 服务器 " + spec.name() + " 连接失败（" + spec.transport() + "，地址 "
                            + spec.endpoint() + "）: " + failure.getMessage(),
                    failure);
        }
    }

    @Override
    public List<McpToolDescriptor> listTools() {
        requireConnected();
        return cachedTools;
    }

    @Override
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        requireConnected();
        McpServerSpec currentSpec = spec;
        String originalName = stripNamespace(qualifiedName, currentSpec);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", originalName);
        params.put("arguments", arguments == null ? Map.of() : arguments);

        String response = post(currentSpec, codec.encodeRequest(
                        requestIds.incrementAndGet(), "tools/call", params),
                requestTimeout, "调用工具 " + qualifiedName);

        Map<String, Object> decoded = codec.decodeToolResult(response);
        Object text = decoded.get("text");
        Object isError = decoded.get("isError");
        boolean error = Boolean.TRUE.equals(isError);
        return new McpToolResult(
                text == null ? "" : String.valueOf(text), error, serverName);
    }

    @Override
    public void close() {
        connected = false;
        cachedTools = List.of();
    }

    /**
     * 拉取并缓存工具清单。
     *
     * @param currentSpec 服务器声明
     * @return 工具描述列表
     */
    private List<McpToolDescriptor> fetchTools(McpServerSpec currentSpec) {
        String response = post(currentSpec, codec.encodeRequest(
                        requestIds.incrementAndGet(), "tools/list", Map.of()),
                requestTimeout, "列举工具");
        List<Map<String, Object>> rawTools = codec.decodeTools(response);
        List<McpToolDescriptor> descriptors = new ArrayList<>(rawTools.size());
        for (Map<String, Object> rawTool : rawTools) {
            Object rawName = rawTool.get("name");
            if (rawName == null) {
                continue;
            }
            String toolName = String.valueOf(rawName).trim();
            if (toolName.isEmpty()) {
                continue;
            }
            Object rawDescription = rawTool.get("description");
            String description = rawDescription == null ? "" : String.valueOf(rawDescription);
            String qualifiedName = qualify(currentSpec, toolName);
            descriptors.add(new McpToolDescriptor(
                    currentSpec.name() + "/" + toolName,
                    toolName,
                    description,
                    qualifiedName,
                    currentSpec.name()));
        }
        return List.copyOf(descriptors);
    }

    /**
     * 发送初始化完成通知 —— 该通知<b>无 id、无响应</b>，失败不影响连接成立。
     *
     * <p><b>为什么必须无 id</b>：通知与请求的区别是协议要求 ——
     * 服务端收到带 id 的 {@code notifications/initialized} 会当成请求并回一条响应，
     * 客户端的响应读取就会错位（下一次请求读到上一条通知的响应）。
     *
     * @param currentSpec 服务器声明
     */
    private void notifyInitialized(McpServerSpec currentSpec) {
        try {
            post(currentSpec, codec.encodeNotification("notifications/initialized", Map.of()),
                    requestTimeout, "发送初始化完成通知");
        } catch (RuntimeException ignored) {
            // 部分 MCP 服务器不实现该通知 —— 通知失败不改变连接结论。
        }
    }

    /**
     * 发送一次 JSON-RPC 请求并返回响应体。
     *
     * @param currentSpec 服务器声明
     * @param body        请求体
     * @param timeout     超时
     * @param operation   操作描述（用于错误信息）
     * @return 响应体
     */
    private String post(McpServerSpec currentSpec, String body, Duration timeout, String operation) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(currentSpec.endpoint()))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        currentSpec.headers().forEach(builder::header);

        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new McpClientException(
                    "MCP 服务器 " + currentSpec.name() + " 的" + operation + "失败: " + exception.getMessage(),
                    exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new McpClientException(
                    "MCP 服务器 " + currentSpec.name() + " 的" + operation + "被中断", exception);
        }
        if (response.statusCode() / 100 != 2) {
            throw new McpClientException(
                    "MCP 服务器 " + currentSpec.name() + " 的" + operation + "失败: HTTP "
                            + response.statusCode());
        }
        return extractBody(currentSpec, response.body());
    }

    /**
     * 提取响应体 —— SSE 传输下响应体是事件帧序列，取出首个 JSON-RPC 负载。
     *
     * @param currentSpec 服务器声明
     * @param body        原始响应体
     * @return JSON-RPC 响应文本
     */
    private static String extractBody(McpServerSpec currentSpec, String body) {
        if (body == null || body.isBlank()) {
            throw new McpClientException(
                    "MCP 服务器 " + currentSpec.name() + " 返回了空响应体");
        }
        if (currentSpec.transport() != McpTransport.SSE) {
            return body;
        }
        StringBuilder payload = new StringBuilder();
        for (String line : body.lines().toList()) {
            String trimmed = line.strip();
            if (!trimmed.startsWith("data:")) {
                continue;
            }
            String data = trimmed.substring("data:".length()).strip();
            if (data.isEmpty() || "[DONE]".equals(data)) {
                continue;
            }
            if (payload.length() > 0) {
                payload.append('\n');
            }
            payload.append(data);
        }
        if (payload.length() == 0) {
            throw new McpClientException(
                    "MCP 服务器 " + currentSpec.name() + " 的 SSE 响应中没有可解析的数据帧");
        }
        return payload.toString();
    }

    /**
     * 计算工具的调用名 —— 命名空间前缀 + 原始工具名。
     *
     * @param currentSpec 服务器声明
     * @param toolName    原始工具名
     * @return 调用名
     */
    private static String qualify(McpServerSpec currentSpec, String toolName) {
        String namespace = currentSpec.namespace();
        if (namespace == null || namespace.isEmpty()) {
            return toolName;
        }
        return namespace + "_" + toolName;
    }

    /**
     * 去掉调用名中的命名空间前缀，还原服务器侧的原始工具名。
     *
     * @param qualifiedName 调用名
     * @param currentSpec   服务器声明
     * @return 原始工具名
     */
    private static String stripNamespace(String qualifiedName, McpServerSpec currentSpec) {
        String namespace = currentSpec.namespace();
        if (namespace == null || namespace.isEmpty()) {
            return qualifiedName;
        }
        String prefix = namespace + "_";
        if (qualifiedName.startsWith(prefix)) {
            return qualifiedName.substring(prefix.length());
        }
        return qualifiedName;
    }

    /**
     * 断言已连接。
     *
     * @throws McpClientException 未连接时抛出
     */
    private void requireConnected() {
        if (!connected) {
            throw new McpClientException("MCP 服务器 " + serverName + " 尚未连接");
        }
    }
}
