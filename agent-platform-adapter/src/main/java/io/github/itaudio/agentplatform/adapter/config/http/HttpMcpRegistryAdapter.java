package io.github.itaudio.agentplatform.adapter.config.http;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort;
import io.github.itaudio.agentplatform.spi.mcp.McpServerToolDefinition;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * HTTP MCP 注册中心适配器 —— MCP 注册中心端口的<b>生产实现</b>（Nacos MCP Registry HTTP OpenAPI 形态）。
 *
 * <p><b>为什么走 HTTP OpenAPI 而不是 Nacos SDK</b>：
 * ADR-0006 / Maven Enforcer 禁止 {@code com.alibaba.nacos:*} 进入平台依赖面。
 * Nacos 3.x MCP Registry 提供 HTTP 开放接口承载服务器/工具定义，
 * 适配器以标准 {@link HttpClient} + Jackson 调用它，换注册中心只换基址与报文格式。
 *
 * <p><b>协议形态</b>（基址为 Nacos 服务端点，如 {@code http://127.0.0.1:8848/nacos}）：
 * <ul>
 *   <li>注册/更新：{@code POST {基址}/mcp/servers}（JSON 体）—— 同 (serverName, version) 幂等更新</li>
 *   <li>注销：{@code DELETE {基址}/mcp/servers/{serverName}/versions/{version}}（幂等）</li>
 *   <li>查找：{@code GET {基址}/mcp/servers/{serverName}/versions/{version}}（404 → 空）</li>
 *   <li>列举：{@code GET {基址}/mcp/servers}</li>
 *   <li>工具发现：{@code GET {基址}/mcp/tools}，无此端点时由列举结果本地展开</li>
 * </ul>
 *
 * <p><b>零厂商类型外泄</b>：公开签名只用 JDK 与 spi 类型；Jackson 只作为私有字段持有。
 * 厂商 SDK 类型不得进入 spi/spec —— 这与既有 {@link HttpRegistryAdapter} 同一口径。
 */
public final class HttpMcpRegistryAdapter implements McpRegistryPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_MCP_REGISTRY_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = McpRegistryPort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

    /** MCP 服务器集合路径。 */
    private static final String SERVERS_PATH = "/mcp/servers";

    /** MCP 工具目录路径。 */
    private static final String TOOLS_PATH = "/mcp/tools";

    /** 注册中心基址。 */
    private final URI baseUri;

    /** 访问凭据；为空表示不需要凭据。 */
    private final String accessToken;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** JSON 编解码器（私有持有，不外泄到公开签名）。 */
    private final ObjectMapper objectMapper;

    /**
     * 以基址构造。
     *
     * @param baseUri 注册中心基址；不可为 {@code null}
     */
    public HttpMcpRegistryAdapter(String baseUri) {
        this(baseUri, null, DEFAULT_REQUEST_TIMEOUT, new ObjectMapper());
    }

    /**
     * 以基址与凭据构造。
     *
     * @param baseUri     注册中心基址；不可为空白
     * @param accessToken 访问凭据；为空表示不需要凭据
     */
    public HttpMcpRegistryAdapter(String baseUri, String accessToken) {
        this(baseUri, accessToken, DEFAULT_REQUEST_TIMEOUT, new ObjectMapper());
    }

    /**
     * 以基址、凭据与超时构造。
     *
     * @param baseUri        注册中心基址；不可为空白
     * @param accessToken    访问凭据；为空表示不需要凭据
     * @param requestTimeout 单次请求超时；不可为 {@code null}
     * @param objectMapper   JSON 编解码器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpMcpRegistryAdapter(
            String baseUri, String accessToken, Duration requestTimeout, ObjectMapper objectMapper) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("MCP 注册中心基址不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        if (objectMapper == null) {
            throw new IllegalArgumentException("JSON 编解码器不能为空");
        }
        this.baseUri = URI.create(baseUri.trim());
        this.accessToken = accessToken;
        this.requestTimeout = requestTimeout;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(requestTimeout).build();
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public RegisteredMcpServer registerServer(McpServerRegistration registration) {
        if (registration == null) {
            throw new IllegalArgumentException("MCP 服务器注册请求不能为空");
        }
        String body = toJson(registrationPayload(registration));
        HttpRequest request = builder(SERVERS_PATH)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = send(request, "注册 MCP 服务器 " + registration.serverName());
        // 注册中心若回显已注册描述则以回显为准（保留其注册时刻）；否则用请求+当前时刻。
        Optional<RegisteredMcpServer> echoed = tryParseServer(response.body());
        if (echoed.isPresent()) {
            return echoed.get();
        }
        Instant now = Instant.now();
        return new RegisteredMcpServer(
                registration.serverName(), registration.description(), registration.endpoint(),
                registration.version(), registration.namespace(), registration.tools(),
                registration.metadata(), now, now);
    }

    @Override
    public void deregisterServer(String serverName, String version) {
        requireBoth(serverName, version);
        HttpRequest request = builder(
                        SERVERS_PATH + "/" + encode(serverName.trim()) + "/versions/" + encode(version.trim()))
                .DELETE()
                .build();
        send(request, "注销 MCP 服务器 " + serverName.trim());
    }

    @Override
    public Optional<RegisteredMcpServer> findServer(String serverName, String version) {
        requireBoth(serverName, version);
        HttpRequest request = builder(
                        SERVERS_PATH + "/" + encode(serverName.trim()) + "/versions/" + encode(version.trim()))
                .GET()
                .build();
        HttpResponse<String> response = sendAllow404(
                request, "查找 MCP 服务器 " + serverName.trim());
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        return tryParseServer(response.body());
    }

    @Override
    public List<RegisteredMcpServer> listServers() {
        HttpRequest request = builder(SERVERS_PATH).GET().build();
        HttpResponse<String> response = send(request, "列举 MCP 服务器");
        return parseServers(response.body());
    }

    @Override
    public List<McpToolDescriptor> discoverTools() {
        HttpRequest request = builder(TOOLS_PATH).GET().build();
        HttpResponse<String> response = sendAllow404(request, "发现 MCP 工具");
        if (response.statusCode() == 404) {
            // 注册中心未提供独立工具目录端点时，由服务器清单本地展开（与契约层展开口径一致）。
            List<McpToolDescriptor> descriptors = new ArrayList<>();
            for (RegisteredMcpServer server : listServers()) {
                descriptors.addAll(server.toolDescriptors());
            }
            return List.copyOf(descriptors);
        }
        return parseToolDescriptors(response.body());
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    // ------------------------------------------------------------------ payload

    /**
     * 把注册请求转成注册中心报文。
     *
     * @param registration 注册请求
     * @return 报文映射
     */
    private static Map<String, Object> registrationPayload(McpServerRegistration registration) {
        Map<String, Object> payload = new LinkedHashMap<>(16);
        payload.put("serverName", registration.serverName());
        payload.put("description", registration.description());
        payload.put("endpoint", registration.endpoint());
        payload.put("version", registration.version());
        payload.put("namespace", registration.namespace());
        List<Map<String, Object>> tools = new ArrayList<>(registration.tools().size());
        for (McpServerToolDefinition tool : registration.tools()) {
            Map<String, Object> toolPayload = new LinkedHashMap<>(16);
            toolPayload.put("name", tool.name());
            toolPayload.put("description", tool.description());
            toolPayload.put("parameters", tool.parameters());
            tools.add(toolPayload);
        }
        payload.put("tools", tools);
        payload.put("metadata", registration.metadata());
        return payload;
    }

    // ------------------------------------------------------------------ parsing

    /**
     * 解析单个服务器描述响应；解析失败或为空时返回空（调用方回退到请求构造）。
     *
     * @param body 响应体
     * @return 服务器描述
     */
    private Optional<RegisteredMcpServer> tryParseServer(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node == null || !node.isObject()) {
                return Optional.empty();
            }
            // 注册中心可能以 {"data": {...}} 信封返回 —— 解开一层。
            JsonNode data = node.get("data");
            if (data != null && data.isObject() && node.get("serverName") == null) {
                node = data;
            }
            if (node.get("serverName") == null) {
                return Optional.empty();
            }
            return Optional.of(toServer(node));
        } catch (Exception exception) {
            return Optional.empty();
        }
    }

    /**
     * 解析服务器清单响应（数组或 {@code {"data":[...]}} 信封）。
     *
     * @param body 响应体
     * @return 服务器描述列表（按服务器名、版本升序，与本地实现同口径）
     */
    private List<RegisteredMcpServer> parseServers(String body) {
        List<RegisteredMcpServer> servers = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            JsonNode array = node.isArray() ? node : node.get("data");
            if (array != null && array.isArray()) {
                for (JsonNode element : array) {
                    if (element.isObject() && element.get("serverName") != null) {
                        servers.add(toServer(element));
                    }
                }
            }
        } catch (Exception exception) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " 解析服务器清单失败: " + exception.getMessage(), exception);
        }
        servers.sort(java.util.Comparator
                .comparing(RegisteredMcpServer::serverName)
                .thenComparing(RegisteredMcpServer::version));
        return List.copyOf(servers);
    }

    /**
     * 解析工具目录响应。
     *
     * @param body 响应体
     * @return 工具描述列表
     */
    private List<McpToolDescriptor> parseToolDescriptors(String body) {
        List<McpToolDescriptor> descriptors = new ArrayList<>();
        if (body == null || body.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            JsonNode array = node.isArray() ? node : node.get("data");
            if (array != null && array.isArray()) {
                for (JsonNode element : array) {
                    String name = text(element, "name");
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    String qualified = text(element, "qualifiedName");
                    descriptors.add(new McpToolDescriptor(
                            textOr(element, "toolId", name),
                            name,
                            textOr(element, "description", ""),
                            qualified == null || qualified.isBlank() ? name : qualified,
                            textOr(element, "serverName", "")));
                }
            }
        } catch (Exception exception) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " 解析工具目录失败: " + exception.getMessage(), exception);
        }
        return List.copyOf(descriptors);
    }

    /**
     * 把 JSON 节点转成已注册服务器描述。
     *
     * @param node 服务器节点
     * @return 服务器描述
     * @throws McpRegistryException 必填字段缺失时抛出
     */
    private RegisteredMcpServer toServer(JsonNode node) {
        List<McpServerToolDefinition> tools = new ArrayList<>();
        JsonNode toolsNode = node.get("tools");
        if (toolsNode != null && toolsNode.isArray()) {
            for (JsonNode toolNode : toolsNode) {
                String name = text(toolNode, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                Map<String, Object> parameters;
                JsonNode paramsNode = toolNode.get("parameters");
                if (paramsNode != null && paramsNode.isObject()) {
                    parameters = objectMapper.convertValue(
                            paramsNode, new TypeReference<Map<String, Object>>() { });
                } else {
                    parameters = Map.of("type", "object", "properties", Map.of());
                }
                tools.add(new McpServerToolDefinition(
                        name, textOr(toolNode, "description", ""), parameters));
            }
        }
        Map<String, String> metadata = new LinkedHashMap<>(16);
        JsonNode metadataNode = node.get("metadata");
        if (metadataNode != null && metadataNode.isObject()) {
            metadataNode.fields().forEachRemaining(entry ->
                    metadata.put(entry.getKey(), entry.getValue().asText("")));
        }
        Instant now = Instant.now();
        return new RegisteredMcpServer(
                textOr(node, "serverName", ""),
                textOr(node, "description", ""),
                textOr(node, "endpoint", ""),
                textOr(node, "version", ""),
                textOr(node, "namespace", ""),
                tools,
                metadata,
                parseInstant(text(node, "registeredAt"), now),
                parseInstant(text(node, "updatedAt"), now));
    }

    /**
     * 读取文本字段。
     *
     * @param node 节点
     * @param key  字段名
     * @return 文本；缺失时为 {@code null}
     */
    private static String text(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? null : value.asText(null);
    }

    /**
     * 读取文本字段并给默认值。
     *
     * @param node         节点
     * @param key          字段名
     * @param defaultValue 缺失时的默认值
     * @return 文本或默认值
     */
    private static String textOr(JsonNode node, String key, String defaultValue) {
        String value = text(node, key);
        return value == null ? defaultValue : value;
    }

    /**
     * 解析时刻文本；非法或缺失时用给定回退时刻。
     *
     * @param raw      原始文本
     * @param fallback 回退时刻
     * @return 时刻
     */
    private static Instant parseInstant(String raw, Instant fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(raw);
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    // ------------------------------------------------------------------ http

    /**
     * 构造带凭据的请求构造器。
     *
     * @param path 相对路径
     * @return 请求构造器
     */
    private HttpRequest.Builder builder(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve(path))
                .timeout(requestTimeout)
                .header("Accept", "application/json");
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("accessToken", accessToken);
        }
        return builder;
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
     * 发送请求并校验 2xx。
     *
     * @param request 请求
     * @param action  动作描述（用于错误定位）
     * @return 响应
     * @throws McpRegistryException 请求失败时抛出
     */
    private HttpResponse<String> send(HttpRequest request, String action) {
        HttpResponse<String> response = sendAllow404(request, action);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " " + action + " 失败: 服务端返回状态码 "
                            + response.statusCode() + "，响应体: " + response.body());
        }
        return response;
    }

    /**
     * 发送请求：IO 错误转契约异常；状态码拦截由调用方决定（404 对查找/发现是合法结果）。
     *
     * @param request 请求
     * @param action  动作描述
     * @return 响应
     * @throws McpRegistryException IO 或中断时抛出
     */
    private HttpResponse<String> sendAllow404(HttpRequest request, String action) {
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " " + action + " 失败: " + exception.getMessage(),
                    exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " " + action + " 被中断", exception);
        }
    }

    /**
     * 序列化请求体。
     *
     * @param payload 报文映射
     * @return JSON 文本
     * @throws McpRegistryException 序列化失败时抛出
     */
    private String toJson(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " 请求编码失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 校验成对参数非空白（与契约层同口径，HTTP 层再拦一道避免发出无意义请求）。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @throws IllegalArgumentException 任一为空白时抛出
     */
    private static void requireBoth(String serverName, String version) {
        if (serverName == null || serverName.isBlank()) {
            throw new IllegalArgumentException("MCP 服务器名不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("MCP 服务版本不能为空");
        }
    }

    /**
     * 对路径段做 URL 编码。
     *
     * @param raw 原始文本
     * @return 编码后文本
     */
    private static String encode(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8);
    }
}
