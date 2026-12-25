package io.github.itaudio.agentplatform.adapter.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.itaudio.agentplatform.adapter.config.http.HttpMcpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.config.local.LocalMcpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.McpRegistryContract;
import io.github.itaudio.agentplatform.spi.config.McpRegistryPort;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * MCP 注册中心端口契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p>生产实现走真实 HTTP 往返：用 JDK 内置 {@link HttpServer} 起桩服务端，
 * 按已对真实 Nacos 3.2.4 联调的管理面形态模拟 {@code /v3/admin/ai/mcp}：
 * POST 注册（同键重复返回 409 code=20005，适配器须转 PUT）、PUT 更新并保持首次发布时间、
 * GET 详情（信封 {@code code/message/data}，不存在返回 404 code=50000）、
 * GET 列表（{@code pageItems} 基本信息）、DELETE 注销（不存在返回 404）。
 * 工具清单存于详情的 {@code toolSpec}，工具发现由适配器本地展开（3.2.x 无独立工具目录端点）。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpRegistryContractTest {

    /** 契约测试跑完后登记本端口已验证的实现（门禁据此放行装配）。 */
    @AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                LocalMcpRegistryAdapter.IMPLEMENTATION_ID,
                HttpMcpRegistryAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("config.mcp-registry", implementationId);
        }
    }

    /** 桩服务端。 */
    private HttpServer server;

    /** JSON 编解码器（桩服务端组装详情用）。 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 「serverName/version」→ 详情 JSON 节点（已含 id 与首次发布时间）。 */
    private final ConcurrentMap<String, ObjectNode> servers = new ConcurrentHashMap<>();

    @BeforeEach
    void startServer() throws IOException {
        servers.clear();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/admin/ai/mcp/list", this::handleList);
        server.createContext("/v3/admin/ai/mcp", this::handleAdmin);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "MCP 注册中心契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部 MCP 注册中心实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<McpRegistryPort> registryFactory) {
        McpRegistryContract.verify(registryFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        McpRegistryContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    /**
     * 全部实现条目 —— 新增实现只需在这里加一条。
     *
     * @return 实现条目清单
     */
    private List<McpRegistryContract.Implementation> implementationEntries() {
        return List.of(
                new McpRegistryContract.Implementation(
                        "LocalMcpRegistryAdapter（降级实现）",
                        (Supplier<McpRegistryPort>) LocalMcpRegistryAdapter::new),
                new McpRegistryContract.Implementation(
                        "HttpMcpRegistryAdapter（生产实现）",
                        (Supplier<McpRegistryPort>) () -> {
                            // 桩服务端为进程内共享状态：每次契约断言取干净实例时必须清空，
                            // 否则上一条断言注册的服务器会泄漏到下一条（如空注册表断言）。
                            servers.clear();
                            return new HttpMcpRegistryAdapter(
                                    "http://127.0.0.1:" + server.getAddress().getPort());
                        }));
    }

    /** 全部实现 —— 参数化运行来源。 */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.registryFactory()));
    }

    // ------------------------------------------------------------------ stub: 管理面

    /**
     * 处理 {@code /v3/admin/ai/mcp} 的 POST（注册）/PUT（更新）/GET（详情）/DELETE（注销）。
     *
     * @param exchange HTTP 交换
     * @throws IOException 写出失败时抛出
     */
    private void handleAdmin(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        Map<String, String> query = parseParams(exchange.getRequestURI().getRawQuery());
        switch (method) {
            case "POST" -> handleRegister(exchange, false);
            case "PUT" -> handleRegister(exchange, true);
            case "GET" -> {
                ObjectNode detail = servers.get(key(query.get("mcpName"), query.get("version")));
                if (detail == null) {
                    respond(exchange, 404, errorBody(50000, "MCP server not found"));
                } else {
                    respond(exchange, 200, successBody(detail));
                }
            }
            case "DELETE" -> {
                ObjectNode removed = servers.remove(key(query.get("mcpName"), query.get("version")));
                if (removed == null) {
                    respond(exchange, 404, errorBody(50000, "MCP server not found"));
                } else {
                    respond(exchange, 200, successBody("\"ok\""));
                }
            }
            default -> respond(exchange, 405, errorBody(20001, "method not allowed"));
        }
    }

    /**
     * 处理列举：返回基本信息分页（与真实 Nacos 3.2.4 相同，工具清单须另拉详情）。
     *
     * @param exchange HTTP 交换
     * @throws IOException 写出失败时抛出
     */
    private void handleList(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseParams(exchange.getRequestURI().getRawQuery());
        int pageNo = parseInt(query.get("pageNo"), 1);
        int pageSize = parseInt(query.get("pageSize"), 100);
        List<ObjectNode> all = servers.values().stream()
                .sorted((a, b) -> a.get("name").asText().compareTo(b.get("name").asText()))
                .toList();
        int from = Math.min(all.size(), (pageNo - 1) * pageSize);
        int to = Math.min(all.size(), from + pageSize);
        StringBuilder items = new StringBuilder();
        for (ObjectNode detail : all.subList(from, to)) {
            if (!items.isEmpty()) {
                items.append(',');
            }
            items.append(detail.toString());
        }
        int pagesAvailable = all.isEmpty() ? 0 : (all.size() + pageSize - 1) / pageSize;
        String body = "{\"code\":0,\"message\":\"success\",\"data\":{"
                + "\"totalCount\":" + all.size()
                + ",\"pageNumber\":" + pageNo
                + ",\"pagesAvailable\":" + pagesAvailable
                + ",\"pageItems\":[" + items + "]}}";
        respond(exchange, 200, body);
    }

    /**
     * 处理注册（POST）与更新（PUT）：POST 同键已存在时返回 409（真实 3.2.4 行为），
     * PUT 覆盖内容但保留 id 与首次发布时间（{@code versionDetail.release_date}）。
     *
     * @param exchange HTTP 交换
     * @param update   是否为更新形态
     * @throws IOException 写出失败时抛出
     */
    private void handleRegister(HttpExchange exchange, boolean update) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> form = parseParams(body);
        String name = form.get("mcpName");
        String version = form.get("version");
        String k = key(name, version);
        ObjectNode existing = servers.get(k);
        if (!update && existing != null) {
            respond(exchange, 409,
                    "{\"code\":20005,\"message\":\"resource conflict\",\"data\":\"mcp server has existed\"}");
            return;
        }
        JsonNode serverSpec = objectMapper.readTree(form.get("serverSpecification"));
        JsonNode toolSpec = objectMapper.readTree(form.get("toolSpecification"));
        ObjectNode detail = objectMapper.createObjectNode();
        serverSpec.fields().forEachRemaining(entry -> detail.set(entry.getKey(), entry.getValue()));
        if (existing != null) {
            detail.put("id", existing.get("id").asText());
            detail.set("versionDetail", existing.get("versionDetail"));
        } else {
            detail.put("id", UUID.randomUUID().toString());
            ObjectNode versionDetail = detail.withObject("versionDetail");
            if (versionDetail.get("release_date") == null) {
                versionDetail.put("release_date", Instant.now().toString());
            }
            if (versionDetail.get("is_latest") == null) {
                versionDetail.put("is_latest", true);
            }
        }
        detail.set("toolSpec", toolSpec);
        servers.put(k, detail);
        respond(exchange, 200, successBody("\"" + detail.get("id").asText() + "\""));
    }

    // ------------------------------------------------------------------ stub: helpers

    /**
     * 写出响应。
     *
     * @param exchange HTTP 交换
     * @param status   状态码
     * @param body     响应体
     * @throws IOException 写出失败时抛出
     */
    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /**
     * 成功信封。
     *
     * @param dataJson data 的 JSON 文本（节点或带引号字符串字面量）
     * @return 信封文本
     */
    private static String successBody(String dataJson) {
        return "{\"code\":0,\"message\":\"success\",\"data\":" + dataJson + "}";
    }

    /**
     * 成功信封（节点形态）。
     *
     * @param data 数据节点
     * @return 信封文本
     */
    private static String successBody(JsonNode data) {
        return successBody(data.toString());
    }

    /**
     * 错误信封。
     *
     * @param code    错误码
     * @param message 错误消息
     * @return 信封文本
     */
    private static String errorBody(int code, String message) {
        return "{\"code\":" + code + ",\"message\":\"" + message + "\",\"data\":null}";
    }

    /**
     * 索引键。
     *
     * @param serverName 服务器名
     * @param version    版本号
     * @return 键
     */
    private static String key(String serverName, String version) {
        return serverName + "/" + version;
    }

    /**
     * 解析查询串/表单体（{@code k=v&k2=v2}，URL 解码）。
     *
     * @param raw 原始文本，可为 {@code null}
     * @return 参数映射
     */
    private static Map<String, String> parseParams(String raw) {
        Map<String, String> params = new java.util.LinkedHashMap<>(16);
        if (raw == null || raw.isBlank()) {
            return params;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                params.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            } else {
                params.put(
                        URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

    /**
     * 解析整数参数，非法时用默认值。
     *
     * @param raw          原始文本
     * @param defaultValue 默认值
     * @return 整数值
     */
    private static int parseInt(String raw, int defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException exception) {
            return defaultValue;
        }
    }
}
