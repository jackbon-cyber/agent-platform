package io.github.itaudio.agentplatform.adapter.memory.mem0;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0EpisodicStore.Mem0Client;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * mem0 HTTP 客户端的真实网络行为守护（5.3）。
 *
 * <p><b>为什么用 JDK 内置的 {@code com.sun.net.httpserver.HttpServer}</b>：
 * 这是真实 HTTP 往返（真实 socket、真实请求行、真实响应体），
 * 而不引入任何新依赖 —— 满足「不引入任何新依赖」的约束，
 * 又比假客户端更贴近生产：路径拼接、请求方法、认证头、请求体、
 * 状态码映射、响应解析全部走真实链路。
 *
 * <p><b>测被测对象</b>：本测试断言的是 {@link Mem0HttpClient} 自身的行为，
 * 而非 {@link Mem0EpisodicStore} 的适配逻辑（后者另有测试）。
 */
class Mem0HttpClientTest {

    /** 本地假服务。 */
    private HttpServer server;

    /** 服务基址。 */
    private URI baseUri;

    /** 收到的请求记录。 */
    private final List<CapturedRequest> requests = new ArrayList<>();

    /** 下一次响应要返回的状态码。 */
    private volatile int responseStatus = 200;

    /** 下一次响应要返回的响应体。 */
    private volatile String responseBody = "[]";

    /** 记录收到的请求。 */
    private record CapturedRequest(
            String method,
            String path,
            String authorization,
            String contentType,
            String body) {
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // <b>为什么必须给线程池</b>：HttpServer 默认用**单线程**执行器
        // —— 一个请求没处理完，后面的请求全部排队。
        // 全量测试时机器被占满（AgentStateAccessorTest 单类要跑 65 秒），
        // 单线程假服务 + 5 秒请求超时 = 随机出现「网络传输错误」——
        // 那是**测试夹具的脆弱性**，不是被测对象的行为。
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", this::handle);
        server.start();
        baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            // <b>为什么用 stop(1) 而不是 stop(0)</b>：stop(0) 立即中断，
            // 正在写回响应的连接会被硬切掉 —— 客户端随即看到
            // 「网络传输错误」。给 1 秒优雅关闭窗口，
            // 让在途请求把响应写完。
            server.stop(1);
        }
    }

    /** 处理请求 —— 记录请求并返回预置响应。 */
    private void handle(HttpExchange exchange) throws IOException {
        String body;
        try (InputStream input = exchange.getRequestBody()) {
            body = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        requests.add(new CapturedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                body));
        byte[] payload = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(responseStatus, payload.length);
        exchange.getResponseBody().write(payload);
        exchange.close();
    }

    /** 创建一个指向本地假服务的客户端。 */
    private Mem0HttpClient newClient() {
        return new Mem0HttpClient(
                baseUri,
                "test-api-key",
                new TestJsonCodec(),
                // <b>为什么超时放宽到 30 秒</b>：本测试走的是**真实 socket 往返**，
                // 超时值取得比生产默认值还小，就会把「机器忙」误报成「服务不可用」。
                // 生产默认是连接 5 秒 / 请求 30 秒；测试用同样的口径，
                // 避免全量测试时的偶发超时变成随机红灯。
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
                Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("5.3 写入走 POST /memories —— 路径与方法正确")
    void addUsesPostMemories() {
        newClient().add(new Mem0Client.AddRequest(
                "e-1", "内容", "tenant-1", "alice", 0.8d, java.time.Instant.parse("2026-11-10T00:00:00Z")));

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).method()).isEqualTo("POST");
        assertThat(requests.get(0).path()).isEqualTo("/memories");
    }

    @Test
    @DisplayName("5.3 请求带 Authorization: Bearer 头")
    void requestsCarryBearerAuthorization() {
        newClient().search("会议", 5, "tenant-1", "alice");

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).authorization())
                .as("认证头必须按 mem0 的 Bearer 约定发送")
                .isEqualTo("Bearer test-api-key");
    }

    @Test
    @DisplayName("5.3 检索走 POST /memories/search，作用域 filters 进入请求体")
    void searchUsesPostMemoriesSearchWithScopeFilters() {
        newClient().search("会议", 5, "tenant-1", "alice");

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).method()).isEqualTo("POST");
        assertThat(requests.get(0).path()).isEqualTo("/memories/search");
        assertThat(requests.get(0).body())
                .as("作用域过滤必须进入请求体 —— 过滤发生在服务端")
                .contains("tenant-1")
                .contains("alice")
                .contains("会议");
    }

    @Test
    @DisplayName("5.3 列出走 POST /memories/list，作用域 filters 进入请求体")
    void listUsesPostMemoriesListWithScopeFilters() {
        newClient().list("tenant-1", "alice");

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).path()).isEqualTo("/memories/list");
        assertThat(requests.get(0).body())
                .contains("tenant-1")
                .contains("alice");
    }

    @Test
    @DisplayName("5.3 带上限的列出走 POST /memories/list，条数上限下推到请求体")
    void listWithTopKPushesLimitIntoRequestBody() {
        newClient().list("tenant-1", "alice", 3);

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).method()).isEqualTo("POST");
        assertThat(requests.get(0).path()).isEqualTo("/memories/list");
        assertThat(requests.get(0).body())
                .as("条数上限必须下推到服务端 —— 能少拉就别拉全量")
                .contains("\"limit\"")
                .contains("3")
                .contains("tenant-1")
                .contains("alice");
    }

    @Test
    @DisplayName("5.3 归档走 PATCH /memories/{id}")
    void archiveUsesPatchOnMemoryPath() {
        newClient().archive("e-1", "tenant-1", "alice");

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).method()).isEqualTo("PATCH");
        assertThat(requests.get(0).path()).isEqualTo("/memories/e-1");
        assertThat(requests.get(0).body())
                .contains("tenant-1")
                .contains("alice");
    }

    @Test
    @DisplayName("5.3 2xx 响应被解析为情景条目 —— 字段映射正确")
    void successfulResponseIsParsedIntoEntries() {
        responseBody = """
                [
                  {
                    "id": "e-1",
                    "memory": "一次重要会议",
                    "metadata": {
                      "tenant_id": "tenant-1",
                      "owner_key": "alice",
                      "weight": 0.7,
                      "created_at": "2026-11-10T00:00:00Z",
                      "archived": false
                    }
                  }
                ]
                """;

        List<Mem0Client.MemoryEntry> entries = newClient().search("会议", 5, "tenant-1", "alice");

        assertThat(entries).hasSize(1);
        assertThat(entries.get(0).id()).isEqualTo("e-1");
        assertThat(entries.get(0).content()).isEqualTo("一次重要会议");
        assertThat(entries.get(0).tenantId()).isEqualTo("tenant-1");
        assertThat(entries.get(0).ownerKey()).isEqualTo("alice");
        assertThat(entries.get(0).weight()).isEqualTo(0.7d);
        assertThat(entries.get(0).createdAt()).isEqualTo(java.time.Instant.parse("2026-11-10T00:00:00Z"));
        assertThat(entries.get(0).archived()).isFalse();
    }

    @Test
    @DisplayName("5.3 401 映射为 Mem0ClientException —— 认证失败")
    void unauthorizedIsMappedToClientException() {
        responseStatus = 401;
        responseBody = "{\"error\":\"unauthorized\"}";

        assertThatThrownBy(() -> newClient().search("会议", 5, "tenant-1", "alice"))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("401")
                .hasMessageContaining("认证");
    }

    @Test
    @DisplayName("5.3 403 映射为 Mem0ClientException —— 授权失败")
    void forbiddenIsMappedToClientException() {
        responseStatus = 403;
        responseBody = "{\"error\":\"forbidden\"}";

        assertThatThrownBy(() -> newClient().search("会议", 5, "tenant-1", "alice"))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("403")
                .hasMessageContaining("认证");
    }

    @Test
    @DisplayName("5.3 4xx 映射为 Mem0ClientException —— 请求非法")
    void clientErrorIsMappedToClientException() {
        responseStatus = 422;
        responseBody = "{\"error\":\"invalid\"}";

        assertThatThrownBy(() -> newClient().search("会议", 5, "tenant-1", "alice"))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("422")
                .hasMessageContaining("请求非法");
    }

    @Test
    @DisplayName("5.3 5xx 映射为 Mem0ClientException —— 服务端故障")
    void serverErrorIsMappedToClientException() {
        responseStatus = 503;
        responseBody = "{\"error\":\"unavailable\"}";

        assertThatThrownBy(() -> newClient().search("会议", 5, "tenant-1", "alice"))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("503")
                .hasMessageContaining("服务端");
    }

    @Test
    @DisplayName("5.3 网络异常映射为 Mem0ClientException —— 传输失败")
    void networkFailureIsMappedToClientException() {
        server.stop(0);

        assertThatThrownBy(() -> newClient().search("会议", 5, "tenant-1", "alice"))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("网络");
    }

    @Test
    @DisplayName("5.3 写入失败同样映射为 Mem0ClientException")
    void addFailureIsMappedToClientException() {
        responseStatus = 500;
        responseBody = "{\"error\":\"boom\"}";

        assertThatThrownBy(() -> newClient().add(new Mem0Client.AddRequest(
                "e-1", "内容", "tenant-1", "alice", 1.0d, java.time.Instant.EPOCH)))
                .isInstanceOf(Mem0EpisodicStore.Mem0ClientException.class)
                .hasMessageContaining("500");
    }

    @Test
    @DisplayName("5.3 归档成功返回 true")
    void archiveReturnsTrueOnSuccess() {
        assertThat(newClient().archive("e-1", "tenant-1", "alice")).isTrue();
    }

    /**
     * 极简 JSON 编解码器 —— 只实现本测试需要的字段。
     *
     * <p>刻意不引入任何 JSON 库：HTTP 层的被测行为是
     * 「请求/响应模型与错误映射」，而非 JSON 解析本身。
     *
     * <p>但解析器本身必须是<b>正确</b>的 —— 否则「响应字段解析」这条被测性质
     * 会被测试代码的缺陷掩盖。故此处实现一个递归下降的最小 JSON 解析器，
     * 而非用正则切字符串。
     */
    private static final class TestJsonCodec implements Mem0HttpClient.JsonCodec {

        @Override
        public String encode(Map<String, Object> payload) {
            StringBuilder builder = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> entry : payload.entrySet()) {
                if (!first) {
                    builder.append(',');
                }
                first = false;
                builder.append('"').append(escape(entry.getKey())).append("\":");
                appendValue(builder, entry.getValue());
            }
            return builder.append('}').toString();
        }

        @Override
        public List<Map<String, Object>> decodeEntries(String json) {
            List<Map<String, Object>> entries = new ArrayList<>();
            if (json == null || json.isBlank()) {
                return entries;
            }
            Object parsed = new JsonParser(json).parseValue();
            if (parsed instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> map) {
                        entries.add(castMap(map));
                    }
                }
            }
            return entries;
        }

        /** 把原始类型映射转换为键值映射。 */
        @SuppressWarnings("unchecked")
        private static Map<String, Object> castMap(Map<?, ?> map) {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }

        /** 追加一个 JSON 值。 */
        private static void appendValue(StringBuilder builder, Object value) {
            if (value instanceof Map<?, ?> map) {
                builder.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        builder.append(',');
                    }
                    first = false;
                    builder.append('"').append(escape(String.valueOf(entry.getKey()))).append("\":");
                    appendValue(builder, entry.getValue());
                }
                builder.append('}');
            } else if (value instanceof List<?> list) {
                builder.append('[');
                for (int index = 0; index < list.size(); index++) {
                    if (index > 0) {
                        builder.append(',');
                    }
                    appendValue(builder, list.get(index));
                }
                builder.append(']');
            } else if (value instanceof Number number) {
                builder.append(number);
            } else if (value instanceof Boolean bool) {
                builder.append(bool);
            } else {
                builder.append('"').append(escape(String.valueOf(value))).append('"');
            }
        }

        /** 转义 JSON 字符串中的特殊字符。 */
        private static String escape(String value) {
            StringBuilder builder = new StringBuilder();
            for (int index = 0; index < value.length(); index++) {
                char character = value.charAt(index);
                switch (character) {
                    case '"' -> builder.append("\\\"");
                    case '\\' -> builder.append("\\\\");
                    case '\n' -> builder.append("\\n");
                    case '\r' -> builder.append("\\r");
                    case '\t' -> builder.append("\\t");
                    default -> builder.append(character);
                }
            }
            return builder.toString();
        }

        /**
         * 最小递归下降 JSON 解析器 —— 只支持本测试用到的类型。
         */
        private static final class JsonParser {

            /** 待解析的文本。 */
            private final String text;

            /** 当前读取位置。 */
            private int position;

            private JsonParser(String text) {
                this.text = text;
            }

            /** 解析一个 JSON 值。 */
            private Object parseValue() {
                skipWhitespace();
                if (position >= text.length()) {
                    return null;
                }
                char character = text.charAt(position);
                return switch (character) {
                    case '{' -> parseObject();
                    case '[' -> parseArray();
                    case '"' -> parseString();
                    case 't' -> parseLiteral("true", Boolean.TRUE);
                    case 'f' -> parseLiteral("false", Boolean.FALSE);
                    case 'n' -> parseLiteral("null", null);
                    default -> parseNumber();
                };
            }

            /** 解析一个 JSON 对象。 */
            private Map<String, Object> parseObject() {
                Map<String, Object> result = new java.util.LinkedHashMap<>();
                expect('{');
                skipWhitespace();
                if (peek() == '}') {
                    position++;
                    return result;
                }
                while (true) {
                    skipWhitespace();
                    String key = parseString();
                    skipWhitespace();
                    expect(':');
                    Object value = parseValue();
                    result.put(key, value);
                    skipWhitespace();
                    char character = text.charAt(position);
                    position++;
                    if (character == '}') {
                        return result;
                    }
                    if (character != ',') {
                        throw new IllegalStateException("JSON 对象解析失败，位置: " + position);
                    }
                }
            }

            /** 解析一个 JSON 数组。 */
            private List<Object> parseArray() {
                List<Object> result = new ArrayList<>();
                expect('[');
                skipWhitespace();
                if (peek() == ']') {
                    position++;
                    return result;
                }
                while (true) {
                    result.add(parseValue());
                    skipWhitespace();
                    char character = text.charAt(position);
                    position++;
                    if (character == ']') {
                        return result;
                    }
                    if (character != ',') {
                        throw new IllegalStateException("JSON 数组解析失败，位置: " + position);
                    }
                }
            }

            /** 解析一个 JSON 字符串。 */
            private String parseString() {
                expect('"');
                StringBuilder builder = new StringBuilder();
                while (position < text.length()) {
                    char character = text.charAt(position++);
                    if (character == '"') {
                        return builder.toString();
                    }
                    if (character == '\\') {
                        char escaped = text.charAt(position++);
                        switch (escaped) {
                            case 'n' -> builder.append('\n');
                            case 'r' -> builder.append('\r');
                            case 't' -> builder.append('\t');
                            case 'u' -> {
                                builder.append((char) Integer.parseInt(
                                        text.substring(position, position + 4), 16));
                                position += 4;
                            }
                            default -> builder.append(escaped);
                        }
                        continue;
                    }
                    builder.append(character);
                }
                throw new IllegalStateException("JSON 字符串未闭合");
            }

            /** 解析一个 JSON 数字。 */
            private Object parseNumber() {
                int start = position;
                while (position < text.length()
                        && (Character.isDigit(text.charAt(position)) || text.charAt(position) == '-'
                                || text.charAt(position) == '.' || text.charAt(position) == 'e'
                                || text.charAt(position) == 'E'
                                || text.charAt(position) == '+')) {
                    position++;
                }
                String value = text.substring(start, position);
                if (value.isEmpty()) {
                    return null;
                }
                if (value.contains(".") || value.contains("e") || value.contains("E")) {
                    return Double.valueOf(value);
                }
                return Long.valueOf(value);
            }

            /** 解析一个字面量。 */
            private Object parseLiteral(String literal, Object value) {
                if (text.startsWith(literal, position)) {
                    position += literal.length();
                    return value;
                }
                throw new IllegalStateException("JSON 字面量解析失败: " + literal);
            }

            /** 跳过空白。 */
            private void skipWhitespace() {
                while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
                    position++;
                }
            }

            /** 查看当前字符。 */
            private char peek() {
                return position < text.length() ? text.charAt(position) : '\0';
            }

            /** 断言当前字符并前移。 */
            private void expect(char expected) {
                skipWhitespace();
                if (position >= text.length() || text.charAt(position) != expected) {
                    throw new IllegalStateException("JSON 解析失败，期望 '" + expected + "'，位置: " + position);
                }
                position++;
            }
        }
    }
}
