package io.github.itaudio.agentplatform.adapter.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.config.http.HttpRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.config.local.LocalRegistryAdapter;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.RegistryContract;
import io.github.itaudio.agentplatform.spi.config.AiRegistryPort;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 注册中心端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条 ——
 * 它就自动受 {@link RegistryContract} 的全部断言约束。
 *
 * <p><b>生产实现走真实 HTTP 往返</b>：
 * HTTP 实现的正确性恰恰在「协议是否说得通」这一段 ——
 * mock 掉 HTTP 客户端等于把这段验证删掉了。
 * 用 JDK 内置 {@link HttpServer} 起真实桩服务端，不引入任何第三方依赖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RegistryContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么要登记</b>：门禁按「已验证实现清单」核对本次装配选中的实现。
     * 不登记的实现会被门禁拒绝进入装配 —— 这正是「新增实现却忘了加进契约测试」
     * 应当被拦住的情形。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                LocalRegistryAdapter.IMPLEMENTATION_ID,
                HttpRegistryAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("config.registry", implementationId);
        }
    }

    /** 注册中心桩服务端。 */
    private HttpServer server;

    /** 桩服务端维护的实例表 —— 服务名 → 实例标识 → 地址。 */
    private final ConcurrentMap<String, ConcurrentMap<String, String>> instances =
            new ConcurrentHashMap<>();

    /** 桩服务端维护的版本指针。 */
    private final ConcurrentMap<String, String> versionPointers = new ConcurrentHashMap<>();

    @BeforeEach
    void startServer() throws IOException {
        // 桩服务端的状态必须逐用例清空 ——
        // 否则上一条断言设定过的版本指针会泄漏到下一条断言里，
        // 让「未设定时返回空」这类断言依赖于执行顺序。
        instances.clear();
        versionPointers.clear();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/instance", exchange -> {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("POST".equals(method) && path.equals("/instance")) {
                handleRegister(exchange);
                return;
            }
            if ("DELETE".equals(method)) {
                handleDeregister(path);
                respond(exchange, 200, "ok");
                return;
            }
            if ("PUT".equals(method) && path.startsWith("/instance/beat/")) {
                handleHeartbeat(exchange, path);
                return;
            }
            if ("GET".equals(method) && path.startsWith("/instance/list/")) {
                handleList(exchange, path);
                return;
            }
            if (path.startsWith("/instance/version/")) {
                handleVersion(exchange, method, path);
                return;
            }
            respond(exchange, 404, "not found");
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @ParameterizedTest(name = "注册中心契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部注册中心实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<AiRegistryPort> registryFactory) {
        RegistryContract.verify(registryFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        RegistryContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    /**
     * 全部注册中心实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.registryFactory()));
    }

    /**
     * 全部注册中心实现条目 —— 参数化运行与清单级断言共用的<b>单一来源</b>。
     *
     * @return 实现条目清单
     */
    private List<RegistryContract.Implementation> implementationEntries() {
        return List.of(
                new RegistryContract.Implementation(
                        "LocalRegistryAdapter（降级实现）",
                        (Supplier<AiRegistryPort>) LocalRegistryAdapter::new),
                new RegistryContract.Implementation(
                        "HttpRegistryAdapter（生产实现）",
                        (Supplier<AiRegistryPort>) () -> new HttpRegistryAdapter(
                                "http://127.0.0.1:" + server.getAddress().getPort())));
    }

    /**
     * 处理注册请求。
     *
     * @param exchange HTTP 交换
     * @throws IOException 写出响应失败时抛出
     */
    private void handleRegister(com.sun.net.httpserver.HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String serviceName = parameterOf(body, "serviceName");
        String instanceId = parameterOf(body, "instanceId");
        String address = parameterOf(body, "ip");
        instances.computeIfAbsent(serviceName, ignored -> new ConcurrentHashMap<>())
                .put(instanceId, address);
        respond(exchange, 200, "ok");
    }

    /**
     * 处理注销请求。
     *
     * @param path 请求路径
     */
    private void handleDeregister(String path) {
        // 路径形如 /instance/{serviceName}/{instanceId}。
        String[] segments = path.split("/");
        if (segments.length < 4) {
            return;
        }
        ConcurrentMap<String, String> serviceInstances = instances.get(segments[2]);
        if (serviceInstances != null) {
            serviceInstances.remove(segments[3]);
        }
    }

    /**
     * 处理心跳请求。
     *
     * @param exchange HTTP 交换
     * @param path     请求路径
     * @throws IOException 写出响应失败时抛出
     */
    private void handleHeartbeat(
            com.sun.net.httpserver.HttpExchange exchange, String path) throws IOException {
        // 路径形如 /instance/beat/{serviceName}/{instanceId} ——
        // 「beat」占一段，因此服务名在第 3 段、实例标识在第 4 段。
        String[] segments = path.split("/");
        if (segments.length < 5) {
            respond(exchange, 404, "not found");
            return;
        }
        ConcurrentMap<String, String> serviceInstances = instances.get(segments[3]);
        boolean registered = serviceInstances != null && serviceInstances.containsKey(segments[4]);
        // 心跳只续期不注册 —— 未注册实例的心跳必须被服务端拒绝。
        respond(exchange, registered ? 200 : 404, registered ? "ok" : "instance not registered");
    }

    /**
     * 处理实例列举请求。
     *
     * @param exchange HTTP 交换
     * @param path     请求路径
     * @throws IOException 写出响应失败时抛出
     */
    private void handleList(
            com.sun.net.httpserver.HttpExchange exchange, String path) throws IOException {
        // 路径形如 /instance/list/{serviceName}。
        String[] segments = path.split("/");
        String serviceName = segments.length >= 4 ? segments[3] : "";
        ConcurrentMap<String, String> serviceInstances = instances.get(serviceName);
        StringBuilder payload = new StringBuilder("{\"hosts\":[");
        if (serviceInstances != null) {
            boolean first = true;
            for (java.util.Map.Entry<String, String> entry : serviceInstances.entrySet()) {
                if (!first) {
                    payload.append(',');
                }
                first = false;
                payload.append("{\"instanceId\":\"").append(entry.getKey()).append("\",")
                        .append("\"address\":\"").append(entry.getValue()).append("\",")
                        .append("\"registeredAt\":\"").append(Instant.now()).append("\",")
                        .append("\"lastHeartbeat\":\"").append(Instant.now()).append("\"}");
            }
        }
        payload.append("]}");
        respond(exchange, 200, payload.toString());
    }

    /**
     * 处理版本指针请求。
     *
     * @param exchange HTTP 交换
     * @param method   请求方法
     * @param path     请求路径
     * @throws IOException 写出响应失败时抛出
     */
    private void handleVersion(
            com.sun.net.httpserver.HttpExchange exchange, String method, String path)
            throws IOException {
        String[] segments = path.split("/");
        String serviceName = segments.length >= 4 ? segments[3] : "";
        if ("PUT".equals(method)) {
            versionPointers.put(serviceName,
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "ok");
            return;
        }
        respond(exchange, 200, versionPointers.getOrDefault(serviceName, ""));
    }

    /**
     * 写出响应。
     *
     * @param exchange HTTP 交换
     * @param status   状态码
     * @param body     响应体
     * @throws IOException 写出失败时抛出
     */
    private static void respond(
            com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    /**
     * 从表单请求体中读出参数值。
     *
     * @param body 请求体
     * @param name 参数名
     * @return 参数值；未找到时返回空串
     */
    private static String parameterOf(String body, String name) {
        for (String pair : body.split("&")) {
            int separator = pair.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            if (pair.substring(0, separator).equals(name)) {
                return java.net.URLDecoder.decode(
                        pair.substring(separator + 1), StandardCharsets.UTF_8);
            }
        }
        return "";
    }
}
