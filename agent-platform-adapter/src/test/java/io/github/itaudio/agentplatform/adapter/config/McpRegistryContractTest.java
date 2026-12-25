package io.github.itaudio.agentplatform.adapter.config;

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
 * <p>生产实现走真实 HTTP 往返：用 JDK 内置 {@link HttpServer} 起 Nacos MCP Registry 桩服务端，
 * 按 {@code /mcp/servers} 协议保存条目（保留首次注册时刻）、按名+版本查找/注销、
 * {@code /mcp/tools} 返回 404 以验证适配器的本地展开回退。无独立工具目录端点时
 * 适配器由服务器清单展开，与契约层展开口径一致。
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

    /** 「serverName/version」→ 已注入时刻的服务器 JSON。 */
    private final ConcurrentMap<String, String> servers = new ConcurrentHashMap<>();

    @BeforeEach
    void startServer() throws IOException {
        servers.clear();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp/servers", this::handleServers);
        server.createContext("/mcp/tools", exchange -> respond(exchange, 404, "no tool catalog endpoint"));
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

    // ------------------------------------------------------------------ stub

    /**
     * 处理 /mcp/servers 各方法。
     *
     * @param exchange HTTP 交换
     * @throws IOException 写出失败时抛出
     */
    private void handleServers(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        if ("POST".equals(method)) {
            handleRegister(exchange);
            return;
        }
        if ("DELETE".equals(method)) {
            String[] seg = path.split("/");
            // /mcp/servers/{serverName}/versions/{version} -> ["",mcp,servers,name,versions,version]
            if (seg.length >= 6) {
                servers.remove(key(dec(seg[3]), dec(seg[5])));
            }
            respond(exchange, 200, "ok");
            return;
        }
        if ("GET".equals(method)) {
            String[] seg = path.split("/");
            if (seg.length >= 6) {
                String found = servers.get(key(dec(seg[3]), dec(seg[5])));
                respond(exchange, found == null ? 404 : 200, found == null ? "not found" : found);
                return;
            }
            respond(exchange, 200, "[" + String.join(",", servers.values()) + "]");
        }
    }

    /**
     * 处理注册：保存条目，保留首次注册时刻（与契约层幂等更新口径一致），回显已注册描述。
     *
     * @param exchange HTTP 交换
     * @throws IOException 写出失败时抛出
     */
    private void handleRegister(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String serverName = jsonString(body, "serverName");
        String version = jsonString(body, "version");
        String k = key(serverName, version);
        String now = Instant.now().toString();
        String existing = servers.get(k);
        String registeredAt = existing == null ? now : orDefault(jsonString(existing, "registeredAt"), now);
        // 在末尾 } 前注入时刻字段（请求体本身不含）。
        String stored = body.substring(0, body.lastIndexOf('}'))
                + ",\"registeredAt\":\"" + registeredAt + "\",\"updatedAt\":\"" + now + "\"}";
        servers.put(k, stored);
        respond(exchange, 200, stored);
    }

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
     * URL 解码路径段。
     *
     * @param segment 原始段
     * @return 解码后文本
     */
    private static String dec(String segment) {
        return URLDecoder.decode(segment, StandardCharsets.UTF_8);
    }

    /**
     * 给默认值。
     *
     * @param value       原值
     * @param defaultValue 默认值
     * @return 原值或默认值
     */
    private static String orDefault(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }

    /**
     * 从简单 JSON 文本中读出字符串字段（桩服务端够用，不引入解析依赖）。
     *
     * @param json JSON 文本
     * @param field 字段名
     * @return 字段值；未找到时为 {@code null}
     */
    private static String jsonString(String json, String field) {
        String marker = "\"" + field + "\"";
        int keyIndex = json.indexOf(marker);
        if (keyIndex < 0) {
            return null;
        }
        int quoteStart = json.indexOf('"', json.indexOf(':', keyIndex + marker.length()));
        if (quoteStart < 0) {
            return null;
        }
        int quoteEnd = json.indexOf('"', quoteStart + 1);
        return quoteEnd < 0 ? null : json.substring(quoteStart + 1, quoteEnd);
    }
}
