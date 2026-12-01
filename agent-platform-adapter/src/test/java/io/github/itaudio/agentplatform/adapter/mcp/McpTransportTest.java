package io.github.itaudio.agentplatform.adapter.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 传输实现的守护 —— 覆盖 HTTP、SSE 与 STDIO 三种传输方式。
 *
 * <p><b>为什么用真实的本地 HTTP 服务</b>：MCP 客户端的协议行为
 * （握手、列举工具、调用工具、错误响应）只有经真实报文才能验证 ——
 * 用假的 HTTP 客户端替身只能验证「调用了某个方法」，验证不了「报文对不对」。
 * JDK 自带的 {@code com.sun.net.httpserver.HttpServer} 足以起一个本地服务，
 * 不引入任何第三方依赖。
 */
class McpTransportTest {

    /**
     * STDIO 连接的初始化超时（毫秒）。
     *
     * <p><b>为什么给得宽</b>：STDIO 传输每次都要<b>拉起一个 JVM 子进程</b>，
     * 而在 CI 上单元测试还要与容器集成测试（Docker / Kafka / RocketMQ）
     * <b>并行抢占 CPU 与磁盘</b> —— 子进程启动本身可能耗时数十秒。
     * 超时值若定得太紧，<b>健康的一次运行也会被判成失败</b>：
     * 这类「偶发失败」比真缺陷更难查 ——
     * 它把与被测行为毫无关系的负载波动，伪装成「MCP 客户端有问题」。
     * 本用例真正要验证的是「握手 / 列举 / 调用」的协议行为，不是性能。
     */
    private static final long STDIO_CONNECT_TIMEOUT_MILLIS = 60_000L;

    /**
     * STDIO 后续调用的超时（毫秒）—— 与初始化同一量级，理由相同。
     */
    private static final long STDIO_CALL_TIMEOUT_MILLIS = 60_000L;

    /** 本地 HTTP 服务。 */
    private HttpServer server;

    /** 服务收到的请求体。 */
    private final List<String> receivedBodies = new CopyOnWriteArrayList<>();

    /** 服务收到的请求头。 */
    private final List<String> receivedAuthHeaders = new CopyOnWriteArrayList<>();

    /** 服务的响应构造器。 */
    private volatile ResponseFactory responseFactory;

    /** 响应工厂 —— 决定服务端如何回应每个请求。 */
    @FunctionalInterface
    private interface ResponseFactory {
        String respond(String requestBody);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @Test
    @DisplayName("STREAMABLE_HTTP：完成握手、拉取工具清单并调用工具")
    void streamableHttpPerformsHandshakeListsAndCallsTools() throws IOException {
        String endpoint = startServer(body -> {
            if (body.contains("\"initialize\"")) {
                return "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-06-18\"}}";
            }
            if (body.contains("\"tools/list\"")) {
                return "{\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":["
                        + "{\"name\":\"search\",\"description\":\"搜索\",\"inputSchema\":{}}]}}";
            }
            if (body.contains("\"tools/call\"")) {
                return "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":"
                        + "{\"content\":[{\"type\":\"text\",\"text\":\"结果\"}],\"isError\":false}}";
            }
            return "{\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{}}";
        });

        HttpMcpClient client = new HttpMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", endpoint, McpTransport.STREAMABLE_HTTP, true, "ns",
                Map.of(), Map.of("X-Token", "secret"), 5000L, 5000L);

        client.connect(spec);

        List<McpToolDescriptor> tools = client.listTools();
        assertThat(tools).hasSize(1);
        // 命名空间前缀真的落到了注册名上。
        assertThat(tools.get(0).qualifiedName()).isEqualTo("ns_search");
        assertThat(tools.get(0).name()).isEqualTo("search");

        // 握手报文真的发出去了。
        assertThat(receivedBodies).anySatisfy(body -> assertThat(body).contains("\"initialize\""));
        // 请求头真的带上去了。
        assertThat(receivedAuthHeaders).contains("secret");

        McpToolResult result = client.invoke("ns_search", Map.of("q", "x"));
        assertThat(result.isError()).isFalse();
        assertThat(result.content()).contains("结果");
        // 调用时报的是**原名** —— 前缀只在平台侧使用。
        assertThat(receivedBodies).anySatisfy(body ->
                assertThat(body).contains("\"name\":\"search\""));
    }

    @Test
    @DisplayName("SSE：响应体为事件帧序列时同样能解析出 JSON-RPC 响应")
    void sseParsesEventFrames() throws IOException {
        String endpoint = startServer(body -> {
            if (body.contains("\"initialize\"")) {
                return "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}\n\n";
            }
            if (body.contains("\"tools/list\"")) {
                return "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":"
                        + "{\"tools\":[{\"name\":\"fetch\",\"description\":\"抓取\"}]}}\n\n";
            }
            return "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":3,\"result\":"
                    + "{\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}}\n\n";
        });

        HttpMcpClient client = new HttpMcpClient("acme");
        // 超时放宽到 15 秒：本地 HTTP 服务 + 三次往返（initialize / tools/list / call）
        // 在负载高的机器上 5 秒并不宽裕 —— 超时值成了随机失败源，
        // 而本用例真正要验证的是「SSE 事件帧能被解析」，不是性能。
        client.connect(new McpServerSpec(
                "acme", endpoint, McpTransport.SSE, true, "",
                Map.of(), Map.of(), 15_000L, 15_000L));

        assertThat(client.listTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("fetch");
        assertThat(client.invoke("fetch", Map.of()).content()).contains("ok");
    }

    @Test
    @DisplayName("HTTP：服务器返回错误时连接失败并指明服务器")
    void httpErrorResponseFailsConnectionWithServerName() throws IOException {
        String endpoint = startServer(body -> "{\"jsonrpc\":\"2.0\",\"id\":1,\"error\":"
                + "{\"code\":-32601,\"message\":\"方法未找到\"}}");

        HttpMcpClient client = new HttpMcpClient("acme");

        assertThatThrownBy(() -> client.connect(new McpServerSpec(
                "acme", endpoint, McpTransport.STREAMABLE_HTTP, true, "",
                Map.of(), Map.of(), 5000L, 5000L)))
                .isInstanceOf(McpClient.McpClientException.class)
                .hasMessageContaining("acme");
    }

    @Test
    @DisplayName("HTTP：服务器不可达时连接失败并指明服务器（不静默降级）")
    void unreachableServerFailsConnectionWithServerName() {
        HttpMcpClient client = new HttpMcpClient("acme");

        assertThatThrownBy(() -> client.connect(new McpServerSpec(
                "acme", "http://127.0.0.1:1/mcp", McpTransport.STREAMABLE_HTTP, true, "",
                Map.of(), Map.of(), 2000L, 2000L)))
                .isInstanceOf(McpClient.McpClientException.class)
                .hasMessageContaining("acme");
    }

    @Test
    @DisplayName("STDIO：以子进程方式启动服务器，按行分隔 JSON-RPC 通信")
    void stdioRunsServerAsSubprocess() throws Exception {
        // 用 JDK 自带的 java 启动一个极小的「服务器」：读一行、回一行。
        String script = createEchoServerScript();
        String command = quote(javaExecutable()) + " " + quote(script);

        StdioMcpClient client = new StdioMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", command, McpTransport.STDIO, true, "ns",
                Map.of(), Map.of(), STDIO_CONNECT_TIMEOUT_MILLIS, STDIO_CALL_TIMEOUT_MILLIS);

        client.connect(spec);

        List<McpToolDescriptor> tools = client.listTools();
        assertThat(tools).hasSize(1);
        assertThat(tools.get(0).qualifiedName()).isEqualTo("ns_echo");

        McpToolResult result = client.invoke("ns_echo", Map.of("x", "1"));
        assertThat(result.isError()).isFalse();
        assertThat(result.content()).contains("echo");

        client.close();
    }

    @Test
    @DisplayName("STDIO：启动命令中的引号被正确剥离（可执行文件路径含空格时不失败）")
    void stdioStripsQuotesFromCommandParts() throws Exception {
        // 【为什么这条守护存在】
        // 启动命令由配置拼装而来，可执行文件路径<b>可能含空格</b>
        // （Windows 的 C:\Program Files\...、Linux 的 /opt/my apps/...）。
        // 配置侧按 shell 惯例用引号括住这类路径，
        // 若客户端只按空白切分，引号会残留在参数里 ——
        // 进程启动时把 "C:\Program" 当成可执行文件，报「No such file or directory」。
        //
        // 【为什么这个缺陷在本地不容易被发现】
        // 多数 Linux 环境的 JDK 路径不含空格（如 /usr/lib/jvm/temurin-21-jdk-amd64/bin/java），
        // 切分结果恰好正确 —— 缺陷要到路径真含空格时才暴露。
        // 因此这里用<b>必含空格</b>的临时目录来构造场景，
        // 让「引号处理」成为被显式守护的行为，而不是环境的巧合。
        Path scriptDir = Files.createTempDirectory("mcp stdio spaced dir");
        Path source = scriptDir.resolve("SpacedMcpServer.java");
        Files.writeString(source, """
                import java.io.*;
                public class SpacedMcpServer {
                    public static void main(String[] args) throws Exception {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
                        PrintWriter writer = new PrintWriter(new OutputStreamWriter(System.out, "UTF-8"), true);
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (!line.contains("\\"id\\"")) {
                                continue;
                            }
                            if (line.contains("initialize")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":1,\\"result\\":{\\"protocolVersion\\":\\"2025-06-18\\"}}");
                            } else if (line.contains("tools/list")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":2,\\"result\\":{\\"tools\\":[{\\"name\\":\\"echo\\",\\"description\\":\\"回声\\"}]}}");
                            } else if (line.contains("tools/call")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":3,\\"result\\":{\\"content\\":[{\\"type\\":\\"text\\",\\"text\\":\\"echo done\\"}],\\"isError\\":false}}");
                            } else {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":9,\\"result\\":{}}");
                            }
                        }
                    }
                }
                """, StandardCharsets.UTF_8);

        // 双引号包裹含空格的路径 —— 与配置侧拼装命令的方式一致
        String command = quote(javaExecutable()) + " " + quote(source.toString());

        StdioMcpClient client = new StdioMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", command, McpTransport.STDIO, true, "ns",
                Map.of(), Map.of(), STDIO_CONNECT_TIMEOUT_MILLIS, STDIO_CALL_TIMEOUT_MILLIS);

        client.connect(spec);

        List<McpToolDescriptor> tools = client.listTools();
        assertThat(tools).hasSize(1);
        assertThat(tools.get(0).qualifiedName()).isEqualTo("ns_echo");

        client.close();
    }

    @Test
    @DisplayName("STDIO：传输方式不匹配时立即拒绝（不启动子进程）")
    void stdioRejectsNonStdioTransport() {
        StdioMcpClient client = new StdioMcpClient("acme");

        assertThatThrownBy(() -> client.connect(new McpServerSpec(
                "acme", "http://x/mcp", McpTransport.STREAMABLE_HTTP, true, "",
                Map.of(), Map.of(), 5000L, 5000L)))
                .isInstanceOf(McpClient.McpClientException.class)
                .hasMessageContaining("STREAMABLE_HTTP");
    }

    @Test
    @DisplayName("STDIO：握手超时后子进程被强制终止（不留孤儿进程）")
    void stdioInitializationTimeoutTerminatesTheChildProcess() throws Exception {
        String script = createSilentServerScript();
        String command = quote(javaExecutable()) + " " + quote(script);

        StdioMcpClient client = new StdioMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", command, McpTransport.STDIO, true, "",
                Map.of(), Map.of(), 5000L, 1000L);

        assertThatThrownBy(() -> client.connect(spec))
                .isInstanceOf(McpClient.McpClientException.class);

        // 关键断言：超时后子进程确实被终止 —— 不留孤儿进程。
        assertThat(client.isChildProcessAlive())
                .as("超时后子进程必须已被强制终止，不得留下孤儿进程")
                .isFalse();
    }

    @Test
    @DisplayName("STDIO：握手无响应时按 initializationTimeoutMillis 中断，并终止子进程")
    void stdioInitializationTimeoutAbortsAndKillsProcess() throws Exception {
        // 「沉默服务器」：读一行就永远不回应 —— 模拟僵死的 MCP 子进程。
        String script = createSilentServerScript();
        String command = quote(javaExecutable()) + " " + quote(script);

        StdioMcpClient client = new StdioMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", command, McpTransport.STDIO, true, "",
                Map.of(), Map.of(), 5000L, 500L);

        long startedAt = System.nanoTime();
        assertThatThrownBy(() -> client.connect(spec))
                .isInstanceOf(McpClient.McpClientException.class)
                .hasMessageContaining("acme")
                .hasMessageContaining("500");
        long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000L;

        // 关键断言：超时真的生效了 —— 阻塞时长受超时值约束，
        // 而不是「无超时地等到子进程自己结束」。
        //
        // <b>为什么上限是 30 秒而不是紧贴超时值</b>：
        // 超时触发后还要 {@code destroyProcessForcibly()} 终止子进程，
        // 而在 Windows 上终止一个进程可能耗时数秒（进程树回收、句柄释放）。
        // 把上限压到紧贴 5 秒会让本测试在负载高的机器上<b>随机红</b> ——
        // 而随机红的守护等于没有守护。
        // 这里的判据是「有界」：耗时必须远小于无界阻塞（例如 10 分钟级），
        // 同时不得早于超时值太多（说明超时被误判）。
        assertThat(elapsedMillis)
                .as("握手超时必须在有界的时长内返回，而不是无界阻塞")
                .isLessThan(30_000L);
        assertThat(elapsedMillis)
                .as("握手超时不得早于超时值太多（说明超时被误判）")
                .isGreaterThanOrEqualTo(400L);
    }

    @Test
    @DisplayName("STDIO：握手超时的错误消息含服务器名与超时值")
    void stdioInitializationTimeoutMessageIsLocatable() throws Exception {
        String script = createSilentServerScript();
        String command = quote(javaExecutable()) + " " + quote(script);

        StdioMcpClient client = new StdioMcpClient("acme");
        McpServerSpec spec = new McpServerSpec(
                "acme", command, McpTransport.STDIO, true, "",
                Map.of(), Map.of(), 5000L, 300L);

        assertThatThrownBy(() -> client.connect(spec))
                .isInstanceOf(McpClient.McpClientException.class)
                .hasMessageContaining("acme")
                .hasMessageContaining("300")
                .hasMessageContaining("未响应");
    }

    @Test
    @DisplayName("工厂按传输方式产出对应实现，且列出支持的传输方式")
    void factoryDispatchesByTransport() {
        DefaultMcpClientFactory factory = new DefaultMcpClientFactory();

        assertThat(factory.supportedTransports())
                .containsExactlyInAnyOrder(
                        McpTransport.STREAMABLE_HTTP, McpTransport.SSE, McpTransport.STDIO);
        assertThat(factory.create(new McpServerSpec(
                "a", "http://a/mcp", McpTransport.STREAMABLE_HTTP, true, "",
                Map.of(), Map.of(), null, null)))
                .isInstanceOf(HttpMcpClient.class);
        assertThat(factory.create(new McpServerSpec(
                "b", "cmd", McpTransport.STDIO, true, "",
                Map.of(), Map.of(), null, null)))
                .isInstanceOf(StdioMcpClient.class);
    }

    // ---- 工具方法 -------------------------------------------------------------------

    /**
     * 启动本地 HTTP 服务。
     *
     * @param factory 响应工厂
     * @return 服务地址
     * @throws IOException 启动失败时抛出
     */
    private String startServer(ResponseFactory factory) throws IOException {
        this.responseFactory = factory;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mcp", exchange -> {
            byte[] requestBody = exchange.getRequestBody().readAllBytes();
            receivedBodies.add(new String(requestBody, StandardCharsets.UTF_8));
            receivedAuthHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Token")));

            String response = responseFactory.respond(
                    new String(requestBody, StandardCharsets.UTF_8));
            byte[] responseBody = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, responseBody.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(responseBody);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    /**
     * 返回当前 JVM 的 java 可执行文件路径。
     *
     * @return java 可执行文件路径
     */
    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /**
     * 创建一个「回声服务器」脚本 —— 读一行 JSON-RPC 请求，回一行 JSON-RPC 响应。
     *
     * <p>用 <b>Java 单文件源码模式</b>（{@code java EchoMcpServer.java}）——
     * 不必先调 javac 编译，省掉一个子进程与一个失败点。
     *
     * @return 脚本文件路径
     * @throws IOException 写文件失败时抛出
     */
    private static String createEchoServerScript() throws IOException {
        String script = """
                import java.io.*;
                public class EchoMcpServer {
                    public static void main(String[] args) throws Exception {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
                        PrintWriter writer = new PrintWriter(new OutputStreamWriter(System.out, "UTF-8"), true);
                        String line;
                        while ((line = reader.readLine()) != null) {
                            // 通知（无 id）不回应 —— 与 MCP 协议一致。
                            if (!line.contains("\\"id\\"")) {
                                continue;
                            }
                            if (line.contains("initialize")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":1,\\"result\\":{\\"protocolVersion\\":\\"2025-06-18\\"}}");
                            } else if (line.contains("tools/list")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":2,\\"result\\":{\\"tools\\":[{\\"name\\":\\"echo\\",\\"description\\":\\"回声\\"}]}}");
                            } else if (line.contains("tools/call")) {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":3,\\"result\\":{\\"content\\":[{\\"type\\":\\"text\\",\\"text\\":\\"echo done\\"}],\\"isError\\":false}}");
                            } else {
                                writer.println("{\\"jsonrpc\\":\\"2.0\\",\\"id\\":9,\\"result\\":{}}");
                            }
                        }
                    }
                }
                """;
        Path scriptDir = Files.createTempDirectory("mcp-stdio-test");
        Path source = scriptDir.resolve("EchoMcpServer.java");
        Files.writeString(source, script, StandardCharsets.UTF_8);
        return source.toString();
    }

    /**
     * 创建一个「沉默服务器」脚本 —— 读一行，然后永远不回应。
     *
     * <p>用于模拟僵死的 MCP 子进程：标准输出永不关闭，
     * 若客户端没有超时机制，读取响应就会<b>永久阻塞</b>。
     *
     * @return 脚本文件路径
     * @throws IOException 写文件失败时抛出
     */
    private static String createSilentServerScript() throws IOException {
        String script = """
                import java.io.*;
                public class SilentMcpServer {
                    public static void main(String[] args) throws Exception {
                        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
                        // 读一行就停下，然后永远沉默 —— stdout 不关闭，客户端读不到响应。
                        reader.readLine();
                        Thread.sleep(Long.MAX_VALUE);
                    }
                }
                """;
        Path scriptDir = Files.createTempDirectory("mcp-stdio-silent-test");
        Path source = scriptDir.resolve("SilentMcpServer.java");
        Files.writeString(source, script, StandardCharsets.UTF_8);
        return source.toString();
    }

    /**
     * 为路径加引号（路径中可能含空格）。
     *
     * @param path 路径
     * @return 带引号的路径
     */
    private static String quote(String path) {
        return "\"" + path + "\"";
    }
}
