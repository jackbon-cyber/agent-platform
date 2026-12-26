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
 * HTTP MCP 注册中心适配器 —— MCP 注册中心端口的<b>生产实现</b>（Nacos 3.2.x MCP Registry 管理面）。
 *
 * <p><b>为什么走 HTTP 而不是 Nacos SDK</b>：ADR-0006 / Maven Enforcer 禁止 {@code com.alibaba.nacos:*}
 * 进入平台依赖面。适配器以标准 {@link HttpClient} + Jackson 调用 Nacos 管理面 OpenAPI，
 * 换注册中心只换基址与报文格式。
 *
 * <p><b>已对真实 Nacos 3.2.4 联调的接口形态</b>（基址为服务端点，如 {@code http://127.0.0.1:8848/nacos}）：
 * <ul>
 *   <li>注册：{@code POST /v3/admin/ai/mcp}（表单：mcpName/namespaceId/version/serverSpecification/
 *       toolSpecification/endpointSpecification，后三者为 JSON 字符串），返回 {@code data} 为 MCP ID；</li>
 *   <li>幂等更新：同键重复 POST 返回 409（code=20005），适配器转 {@code PUT}（latest=false、overrideExisting=true）；</li>
 *   <li>详情：{@code GET /v3/admin/ai/mcp?mcpName=&namespaceId=public&version=}，404（code=50000）表示不存在；</li>
 *   <li>列举：{@code GET /v3/admin/ai/mcp/list?pageNo=&pageSize=}（仅基本信息，适配器逐项拉详情补齐工具）；</li>
 *   <li>注销：{@code DELETE /v3/admin/ai/mcp?...}，目标不存在时返回 404，适配器按契约吞掉保持幂等。</li>
 * </ul>
 *
 * <p><b>字段映射</b>：平台的工具命名空间前缀与 Higress 端点在 Nacos 模型中无对应字段，
 * 写入 {@code toolSpecification.extensions} 的 {@code platformNamespace}/{@code platformEndpoint}，
 * 其余 metadata 平铺进同一 extensions；协议固定 {@code mcp-streamable}、端点类型固定 {@code REF}
 * （指向以服务器名注册的 Naming 服务）。读取注册口（9080 {@code /v0/servers}）返回的是官方注册表
 * 视图（仅 name/description/version），工具清单必须走管理面详情，故工具发现由列举结果本地展开。
 *
 * <p><b>注册时刻</b>：详情的 {@code versionDetail.release_date} 在更新（PUT）时保持不变，
 * 映射为 {@code registeredAt}，与契约「幂等更新保留首次注册时刻」一致。
 *
 * <p><b>零厂商类型外泄</b>：公开签名只用 JDK 与 spi 类型；Jackson 只作为私有字段持有。
 */
public final class HttpMcpRegistryAdapter implements McpRegistryPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.CONFIG_MCP_REGISTRY_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = McpRegistryPort.PORT_ID;

    /**
     * 默认请求超时；Nacos 3.2.4 管理面在首次写入或鉴权初始化时偶发数秒级延迟
     * （本地实服注销实测 2.8s，5s 默认值在冷启动窗口出现过 HttpTimeoutException）。
     */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(15);

    /** Nacos AI 资源命名空间（固定 public；平台 namespace 字段另作工具前缀，存入 extensions）。 */
    private static final String NACOS_NAMESPACE_ID = "public";

    /** MCP 管理面基路径（Nacos 3.2.x）。 */
    private static final String ADMIN_MCP_PATH = "/v3/admin/ai/mcp";

    /** MCP 管理面列举路径。 */
    private static final String ADMIN_MCP_LIST_PATH = "/v3/admin/ai/mcp/list";

    /** 协议字面量（AiConstants$Mcp.MCP_PROTOCOL_STREAMABLE）。 */
    private static final String PROTOCOL_STREAMABLE = "mcp-streamable";

    /** 端点类型字面量（AiConstants$Mcp.MCP_ENDPOINT_TYPE_REF）。 */
    private static final String ENDPOINT_TYPE_REF = "REF";

    /** extensions 中承载平台命名空间前缀的键。 */
    private static final String EXTENSION_NAMESPACE = "platformNamespace";

    /** extensions 中承载平台端点的键。 */
    private static final String EXTENSION_ENDPOINT = "platformEndpoint";

    /** 资源冲突状态码（同键重复 POST，须转 PUT 更新）。 */
    private static final int HTTP_CONFLICT = 409;

    /** 列举分页大小。 */
    private static final int LIST_PAGE_SIZE = 100;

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
        Map<String, String> form = buildForm(registration, false);
        HttpRequest create = formBuilder(ADMIN_MCP_PATH)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(urlEncodeForm(form), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = sendAllowStatus(create, "注册 MCP 服务器 " + registration.serverName());
        Instant preservedRegisteredAt = null;
        if (response.statusCode() == HTTP_CONFLICT) {
            // Nacos 3.2.x 同键重复 POST 明确返回 409 而非静默覆盖 —— 转 PUT 幂等更新（契约要求）。
            // 实测 PUT 会刷新 versionDetail.release_date，须先捕获更新前时刻并在回读时恢复，
            // 否则审计轨迹会随每次重启重注册而漂移（契约要求保留首次注册时刻）。
            preservedRegisteredAt = findServer(registration.serverName(), registration.version())
                    .map(RegisteredMcpServer::registeredAt)
                    .orElse(null);
            Map<String, String> updateForm = buildForm(registration, true);
            HttpRequest update = formBuilder(ADMIN_MCP_PATH)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .PUT(HttpRequest.BodyPublishers.ofString(
                            urlEncodeForm(updateForm), StandardCharsets.UTF_8))
                    .build();
            send(update, "更新 MCP 服务器 " + registration.serverName());
        } else if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failure("注册 MCP 服务器 " + registration.serverName(), response);
        }
        // 以管理面详情为准回读：详情与服务端存储一致；幂等更新时恢复更新前的首次注册时刻。
        RegisteredMcpServer registered = findServer(registration.serverName(), registration.version())
                .orElseGet(() -> fallbackRegistered(registration));
        if (preservedRegisteredAt != null) {
            registered = new RegisteredMcpServer(
                    registered.serverName(), registered.description(), registered.endpoint(),
                    registered.version(), registered.namespace(), registered.tools(),
                    registered.metadata(), preservedRegisteredAt, registered.updatedAt());
        }
        return registered;
    }

    @Override
    public void deregisterServer(String serverName, String version) {
        requireBoth(serverName, version);
        HttpRequest request = builder(detailPath(serverName.trim(), version.trim())).DELETE().build();
        HttpResponse<String> response = sendAllowStatus(request, "注销 MCP 服务器 " + serverName.trim());
        // 契约要求注销幂等：目标已不存在（404，code=50000）时视为成功。
        if (response.statusCode() == 404) {
            return;
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failure("注销 MCP 服务器 " + serverName.trim(), response);
        }
    }

    @Override
    public Optional<RegisteredMcpServer> findServer(String serverName, String version) {
        requireBoth(serverName, version);
        HttpRequest request = builder(detailPath(serverName.trim(), version.trim())).GET().build();
        HttpResponse<String> response = sendAllowStatus(request, "查找 MCP 服务器 " + serverName.trim());
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failure("查找 MCP 服务器 " + serverName.trim(), response);
        }
        return parseDetail(response.body());
    }

    @Override
    public List<RegisteredMcpServer> listServers() {
        List<RegisteredMcpServer> servers = new ArrayList<>();
        int pageNo = 1;
        while (true) {
            String path = ADMIN_MCP_LIST_PATH + "?pageNo=" + pageNo + "&pageSize=" + LIST_PAGE_SIZE;
            HttpRequest request = builder(path).GET().build();
            HttpResponse<String> response = send(request, "列举 MCP 服务器");
            JsonNode data = dataNode(response.body(), "列举 MCP 服务器");
            JsonNode items = data == null ? null : data.get("pageItems");
            if (items == null || !items.isArray()) {
                break;
            }
            for (JsonNode item : items) {
                String name = textOr(item, "name", textOr(item, "serverName", ""));
                String version = textOr(item, "version", "");
                if (name.isBlank()) {
                    continue;
                }
                // 列举结果只有基本信息（无工具清单），逐项拉详情补齐后再对外。
                findServer(name, version).ifPresent(servers::add);
            }
            int pagesAvailable = data.get("pagesAvailable") == null
                    ? pageNo : data.get("pagesAvailable").asInt(pageNo);
            if (pageNo >= pagesAvailable) {
                break;
            }
            pageNo++;
        }
        servers.sort(java.util.Comparator
                .comparing(RegisteredMcpServer::serverName)
                .thenComparing(RegisteredMcpServer::version));
        return List.copyOf(servers);
    }

    @Override
    public List<McpToolDescriptor> discoverTools() {
        // Nacos 3.2.x 无独立工具目录端点：由服务器清单本地展开（与契约层展开口径一致）。
        List<McpToolDescriptor> descriptors = new ArrayList<>();
        for (RegisteredMcpServer server : listServers()) {
            descriptors.addAll(server.toolDescriptors());
        }
        return List.copyOf(descriptors);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    // ------------------------------------------------------------------ payload

    /**
     * 构造管理面注册/更新表单（Nacos 3.2.x 要求三个 Specification 为 JSON 字符串字段）。
     *
     * @param registration 注册请求
     * @param update       是否为更新形态（附加 latest/overrideExisting）
     * @return 表单字段（有序）
     */
    private Map<String, String> buildForm(McpServerRegistration registration, boolean update) {
        Map<String, String> form = new LinkedHashMap<>(16);
        form.put("mcpName", registration.serverName());
        form.put("namespaceId", NACOS_NAMESPACE_ID);
        form.put("version", registration.version());
        form.put("serverSpecification", toJson(serverSpecification(registration)));
        form.put("toolSpecification", toJson(toolSpecification(registration)));
        form.put("endpointSpecification", toJson(endpointSpecification(registration.serverName())));
        if (update) {
            form.put("latest", "false");
            form.put("overrideExisting", "true");
        }
        return form;
    }

    /**
     * 平台注册请求 → Nacos {@code McpServerBasicInfo} 报文。
     *
     * @param registration 注册请求
     * @return 报文映射
     */
    private static Map<String, Object> serverSpecification(McpServerRegistration registration) {
        Map<String, Object> basic = new LinkedHashMap<>(16);
        basic.put("name", registration.serverName());
        basic.put("protocol", PROTOCOL_STREAMABLE);
        basic.put("description", registration.description());
        basic.put("version", registration.version());
        basic.put("namespaceId", NACOS_NAMESPACE_ID);
        basic.put("frontProtocol", PROTOCOL_STREAMABLE);
        basic.put("capabilities", List.of("TOOL"));
        basic.put("enabled", Boolean.TRUE);
        basic.put("status", "active");
        Map<String, Object> versionDetail = new LinkedHashMap<>(16);
        versionDetail.put("version", registration.version());
        versionDetail.put("is_latest", Boolean.TRUE);
        basic.put("versionDetail", versionDetail);
        Map<String, Object> serviceRef = new LinkedHashMap<>(16);
        serviceRef.put("namespaceId", NACOS_NAMESPACE_ID);
        serviceRef.put("groupName", "DEFAULT_GROUP");
        serviceRef.put("serviceName", registration.serverName());
        serviceRef.put("transportProtocol", PROTOCOL_STREAMABLE);
        Map<String, Object> remoteConfig = new LinkedHashMap<>(16);
        remoteConfig.put("serviceRef", serviceRef);
        basic.put("remoteServerConfig", remoteConfig);
        return basic;
    }

    /**
     * 平台注册请求 → Nacos {@code McpToolSpecification} 报文（extensions 承载平台字段）。
     *
     * @param registration 注册请求
     * @return 报文映射
     */
    private static Map<String, Object> toolSpecification(McpServerRegistration registration) {
        List<Map<String, Object>> tools = new ArrayList<>(registration.tools().size());
        for (McpServerToolDefinition tool : registration.tools()) {
            Map<String, Object> toolPayload = new LinkedHashMap<>(16);
            toolPayload.put("name", tool.name());
            toolPayload.put("description", tool.description());
            toolPayload.put("inputSchema", tool.parameters());
            tools.add(toolPayload);
        }
        Map<String, Object> extensions = new LinkedHashMap<>(16);
        extensions.put(EXTENSION_NAMESPACE, registration.namespace());
        extensions.put(EXTENSION_ENDPOINT, registration.endpoint());
        extensions.putAll(registration.metadata());
        Map<String, Object> specification = new LinkedHashMap<>(16);
        specification.put("tools", tools);
        specification.put("toolsMeta", Map.of());
        specification.put("specificationType", "json");
        specification.put("extensions", extensions);
        return specification;
    }

    /**
     * 端点报文：REF 类型指向同名 Naming 服务（后端实例由 Higress/业务服务注册到 Nacos）。
     *
     * @param serverName 服务器名（即服务名）
     * @return 报文映射
     */
    private static Map<String, Object> endpointSpecification(String serverName) {
        Map<String, Object> data = new LinkedHashMap<>(16);
        data.put("namespaceId", NACOS_NAMESPACE_ID);
        data.put("groupName", "DEFAULT_GROUP");
        data.put("serviceName", serverName);
        Map<String, Object> endpoint = new LinkedHashMap<>(16);
        endpoint.put("type", ENDPOINT_TYPE_REF);
        endpoint.put("data", data);
        return endpoint;
    }

    // ------------------------------------------------------------------ parsing

    /**
     * 解析管理面详情信封为平台服务器描述；无法识别时返回空（调用方回退到请求构造）。
     *
     * @param body 响应体
     * @return 服务器描述
     */
    private Optional<RegisteredMcpServer> parseDetail(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonNode data = dataNode(body, "解析 MCP 服务器详情");
            if (data == null || !data.isObject() || text(data, "name") == null) {
                return Optional.empty();
            }
            return Optional.of(toServer(data));
        } catch (McpRegistryException exception) {
            throw exception;
        } catch (Exception exception) {
            return Optional.empty();
        }
    }

    /**
     * 把管理面详情节点转成已注册服务器描述。
     *
     * @param node 详情节点（信封内的 data）
     * @return 服务器描述
     */
    private RegisteredMcpServer toServer(JsonNode node) {
        JsonNode toolSpec = node.get("toolSpec");
        JsonNode extensions = toolSpec == null ? null : toolSpec.get("extensions");
        String endpoint = extensions == null ? null : text(extensions, EXTENSION_ENDPOINT);
        String namespace = extensions == null ? null : text(extensions, EXTENSION_NAMESPACE);
        Map<String, String> metadata = new LinkedHashMap<>(16);
        if (extensions != null && extensions.isObject()) {
            extensions.fields().forEachRemaining(entry -> {
                if (!EXTENSION_NAMESPACE.equals(entry.getKey())
                        && !EXTENSION_ENDPOINT.equals(entry.getKey())) {
                    metadata.put(entry.getKey(),
                            entry.getValue().isTextual()
                                    ? entry.getValue().asText("")
                                    : entry.getValue().toString());
                }
            });
        }
        List<McpServerToolDefinition> tools = new ArrayList<>();
        JsonNode toolsNode = toolSpec == null ? null : toolSpec.get("tools");
        if (toolsNode != null && toolsNode.isArray()) {
            for (JsonNode toolNode : toolsNode) {
                String name = text(toolNode, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                Map<String, Object> parameters;
                JsonNode schemaNode = toolNode.get("inputSchema");
                if (schemaNode != null && schemaNode.isObject()) {
                    parameters = objectMapper.convertValue(
                            schemaNode, new TypeReference<Map<String, Object>>() { });
                } else {
                    parameters = Map.of("type", "object", "properties", Map.of());
                }
                tools.add(new McpServerToolDefinition(
                        name, textOr(toolNode, "description", ""), parameters));
            }
        }
        JsonNode versionDetail = node.get("versionDetail");
        String releaseDate = versionDetail == null ? null : text(versionDetail, "release_date");
        Instant now = Instant.now();
        Instant registeredAt = parseInstant(releaseDate, now);
        return new RegisteredMcpServer(
                textOr(node, "name", ""),
                textOr(node, "description", ""),
                endpoint == null || endpoint.isBlank() ? defaultEndpoint(textOr(node, "name", "")) : endpoint,
                textOr(node, "version", ""),
                namespace == null ? "" : namespace,
                tools,
                metadata,
                registeredAt,
                parseInstant(text(node, "updatedAt"), registeredAt));
    }

    /**
     * 端点缺失时的兜底值：REF 形态下端点即同名服务，拼一个可定位的人读标识，
     * 避免因 extensions 缺失而违反契约的非空约束。
     *
     * @param serverName 服务器名
     * @return 兜底端点标识
     */
    private static String defaultEndpoint(String serverName) {
        return PROTOCOL_STREAMABLE + "://" + serverName;
    }

    /**
     * 注册成功但详情回读不到时的回退构造（以请求为准）。
     *
     * @param registration 注册请求
     * @return 服务器描述
     */
    private static RegisteredMcpServer fallbackRegistered(McpServerRegistration registration) {
        Instant now = Instant.now();
        return new RegisteredMcpServer(
                registration.serverName(), registration.description(), registration.endpoint(),
                registration.version(), registration.namespace(), registration.tools(),
                registration.metadata(), now, now);
    }

    /**
     * 解开 Nacos {@code Result} 信封（{@code code/message/data}），非 0 码视为失败。
     *
     * @param body   响应体
     * @param action 动作描述
     * @return data 节点；无 data 时为 {@code null}
     */
    private JsonNode dataNode(String body, String action) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            JsonNode code = node.get("code");
            if (code != null && code.asInt() != 0) {
                throw new McpRegistryException(
                        "MCP 注册中心适配器 " + id() + " " + action + " 失败: 服务端返回 code="
                                + code.asInt() + "，message=" + textOr(node, "message", "")
                                + "，响应体: " + body);
            }
            JsonNode data = node.get("data");
            return data == null ? node : data;
        } catch (McpRegistryException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new McpRegistryException(
                    "MCP 注册中心适配器 " + id() + " " + action
                            + " 解析失败: " + exception.getMessage(), exception);
        }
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
     * 构造带凭据的请求构造器（GET/DELETE 用）。
     *
     * @param path 相对路径（含查询串）
     * @return 请求构造器
     */
    private HttpRequest.Builder builder(String path) {
        return formBuilder(path);
    }

    /**
     * 构造带凭据的请求构造器（POST/PUT 表单用）。
     *
     * @param path 相对路径（含查询串）
     * @return 请求构造器
     */
    private HttpRequest.Builder formBuilder(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(resolve(path))
                .timeout(requestTimeout)
                .header("Accept", "application/json");
        if (accessToken != null && !accessToken.isBlank()) {
            builder.header("accessToken", accessToken);
        }
        return builder;
    }

    /**
     * 详情查询路径（管理面 GET/DELETE 共用）。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @return 相对路径（含查询串）
     */
    private static String detailPath(String serverName, String version) {
        return ADMIN_MCP_PATH + "?mcpName=" + encode(serverName)
                + "&namespaceId=" + NACOS_NAMESPACE_ID
                + "&version=" + encode(version);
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
        HttpResponse<String> response = sendAllowStatus(request, action);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failure(action, response);
        }
        return response;
    }

    /**
     * 发送请求：IO 错误转契约异常；状态码拦截由调用方决定（404/409 对查找/注册是合法结果）。
     *
     * @param request 请求
     * @param action  动作描述
     * @return 响应
     * @throws McpRegistryException IO 或中断时抛出
     */
    private HttpResponse<String> sendAllowStatus(HttpRequest request, String action) {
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
     * 把非 2xx 响应转成可定位的契约异常（透出状态码与响应体，便于与 Nacos 错误码对照）。
     *
     * @param action   动作描述
     * @param response 响应
     * @return 异常
     */
    private McpRegistryException failure(String action, HttpResponse<String> response) {
        return new McpRegistryException(
                "MCP 注册中心适配器 " + id() + " " + action + " 失败: 服务端返回状态码 "
                        + response.statusCode() + "，响应体: " + response.body());
    }

    /**
     * 把表单字段编码为 {@code application/x-www-form-urlencoded} 请求体。
     *
     * @param form 表单字段
     * @return 编码后的请求体
     */
    private static String urlEncodeForm(Map<String, String> form) {
        StringBuilder builder = new StringBuilder();
        form.forEach((key, value) -> {
            if (!builder.isEmpty()) {
                builder.append('&');
            }
            builder.append(encode(key)).append('=').append(encode(value));
        });
        return builder.toString();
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
     * 对路径段/表单字段做 URL 编码。
     *
     * @param raw 原始文本
     * @return 编码后文本
     */
    private static String encode(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8);
    }
}
