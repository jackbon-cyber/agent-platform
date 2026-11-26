package io.github.itaudio.agentplatform.adapter.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * HTTP 模型提供方的行为守护 —— 走<b>真实 HTTP 往返</b>。
 *
 * <p><b>为什么必须用真实服务端</b>：
 * mock 掉 HTTP 客户端等于把「协议是否说得通」这一段验证删掉了，
 * 而协议恰恰是这个实现最可能出错的地方 ——
 * 请求体字段名、服务端响应结构、token 用量取字段的位置，
 * 任何一处与真实服务对不上，mock 都测不出来。
 * 用 JDK 内置 {@link HttpServer} 起真实服务端，
 * 不引入任何第三方依赖。
 *
 * <p><b>为什么断言要覆盖「服务端不可达」</b>：
 * {@code available()} 是装配期的判据 ——
 * 它说「可用」而实际连不上，装配就会选中一个用不了的提供方。
 */
class HttpModelProviderTest {

    /** 服务端返回的 OpenAI 兼容响应体。 */
    private static final String RESPONSE_BODY = """
            {
              "id": "chatcmpl-1",
              "object": "chat.completion",
              "model": "test-model",
              "choices": [
                {
                  "index": 0,
                  "message": {"role": "assistant", "content": "模型回答"},
                  "finish_reason": "stop"
                }
              ],
              "usage": {"prompt_tokens": 23, "completion_tokens": 9, "total_tokens": 32}
            }
            """;

    /** 服务端监听端口 —— 0 表示由系统分配空闲端口。 */
    private HttpServer server;

    /** 服务端的实际基址。 */
    private String baseUrl;

    /** 服务端收到的最近一次请求体。 */
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            lastRequestBody.set(new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = RESPONSE_BODY.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("HTTP 补全读出服务端返回的文本与结束原因")
    void completionReadsTextAndFinishReasonFromTheRealServer() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        ModelResponse response = provider.complete(ModelRequest.of("test-model", "你好"));

        assertThat(response.text()).isEqualTo("模型回答");
        assertThat(response.finishReason()).isEqualTo("stop");
    }

    @Test
    @DisplayName("HTTP token 用量从真实响应中读出，非零时不得被丢弃")
    void tokenUsageIsReadFromTheRealResponse() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        ModelResponse response = provider.complete(ModelRequest.of("test-model", "你好"));

        assertThat(response.inputTokens())
                .as("输入 token 用量必须从真实响应读出")
                .isEqualTo(23);
        assertThat(response.outputTokens())
                .as("输出 token 用量必须从真实响应读出")
                .isEqualTo(9);
        assertThat(response.totalTokens()).isEqualTo(32);
    }

    @Test
    @DisplayName("HTTP 请求体携带模型标识与用户提示词 —— 协议字段名必须对得上")
    void requestBodyCarriesModelAndUserPrompt() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        provider.complete(new ModelRequest(
                "test-model", "系统提示", "用户提示", List.of(), Map.of()));

        assertThat(lastRequestBody.get())
                .as("请求体必须携带模型标识与角色")
                .contains("\"model\":\"test-model\"")
                .contains("\"role\":\"system\"")
                .contains("\"role\":\"user\"")
                .contains("用户提示");
    }

    @Test
    @DisplayName("HTTP 服务端可达时 available 为 true")
    void availableIsTrueWhenTheServerIsReachable() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        assertThat(provider.available()).isTrue();
    }

    @Test
    @DisplayName("HTTP 服务端不可达时 available 为 false —— 装配期据此拒绝选中")
    void availableIsFalseWhenTheServerIsUnreachable() {
        // 端口 1 上不会有服务在监听 —— 用一个确定连不上的端点。
        HttpModelProvider provider = new HttpModelProvider(
                "http://127.0.0.1:1/v1/chat/completions", "test-key", "test-model");

        assertThat(provider.available())
                .as("连不上的服务端必须报告不可用 —— 否则装配会选中一个用不了的提供方")
                .isFalse();
    }

    @Test
    @DisplayName("HTTP 服务端返回错误状态码时补全失败并给出可定位原因")
    void aFailingStatusCodeFailsLoudly() throws IOException {
        HttpServer failingServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        failingServer.createContext("/v1/chat/completions", exchange -> {
            byte[] body = "服务不可用".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        failingServer.start();
        try {
            HttpModelProvider provider = new HttpModelProvider(
                    "http://127.0.0.1:" + failingServer.getAddress().getPort()
                            + "/v1/chat/completions",
                    "test-key", "test-model");

            assertThatThrownBy(() -> provider.complete(ModelRequest.of("test-model", "你好")))
                    .isInstanceOf(ModelProviderPort.ModelProviderException.class)
                    .hasMessageContaining("503");
        } finally {
            failingServer.stop(0);
        }
    }

    @Test
    @DisplayName("HTTP 能力声明包含提供方标识，且不谎称支持流式")
    void capabilityDeclaresProviderWithoutClaimingStreaming() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        assertThat(provider.capability().attribute(ModelProviderPort.PROVIDER))
                .contains(HttpModelProvider.IMPLEMENTATION_ID);
        assertThat(provider.capability().attribute(ModelProviderPort.SUPPORTS_STREAMING))
                .contains("false");
    }

    @Test
    @DisplayName("HTTP 补全空请求被拒绝")
    void aNullRequestIsRejected() {
        HttpModelProvider provider = new HttpModelProvider(
                baseUrl + "/v1/chat/completions", "test-key", "test-model");

        assertThatThrownBy(() -> provider.complete(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("HTTP 空基址在构造时被拒绝")
    void aBlankEndpointIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new HttpModelProvider("  ", "test-key", "test-model"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("HTTP 可用性探测不发 POST —— 探测不得触碰计费路径")
    void availabilityProbeDoesNotUseTheBillingPostPath() throws IOException {
        AtomicReference<String> probeMethod = new AtomicReference<>();
        HttpServer recordingServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        recordingServer.createContext("/v1/chat/completions", exchange -> {
            probeMethod.set(exchange.getRequestMethod());
            byte[] body = RESPONSE_BODY.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        recordingServer.start();
        try {
            HttpModelProvider provider = new HttpModelProvider(
                    "http://127.0.0.1:" + recordingServer.getAddress().getPort()
                            + "/v1/chat/completions",
                    "test-key", "test-model");

            assertThat(provider.available()).isTrue();

            assertThat(probeMethod.get())
                    .as("探测必须用 GET —— 用 POST 探测等于每次探测都可能产生一次计费调用")
                    .isEqualTo("GET");
        } finally {
            recordingServer.stop(0);
        }
    }

    @Test
    @DisplayName("HTTP 输出文本取自 choices[0].message —— 不得被请求回显里的 content 顶替")
    void outputTextIsReadFromTheFirstChoiceMessage() throws IOException {
        // 部分网关会在响应里回显请求 —— 回显中含一个未转义的 content 字段，
        // 且排在 choices 之前。整篇扫描取「第一个 content」会取到用户提示词。
        String bodyWithRequestEcho = """
                {
                  "request": {
                    "messages": [
                      {"role": "user", "content": "用户提示词"}
                    ]
                  },
                  "choices": [
                    {
                      "index": 0,
                      "message": {"role": "assistant", "content": "真正的模型回答"},
                      "finish_reason": "stop"
                    }
                  ],
                  "usage": {"prompt_tokens": 5, "completion_tokens": 3}
                }
                """;
        HttpServer echoServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        echoServer.createContext("/v1/chat/completions", exchange -> {
            byte[] body = bodyWithRequestEcho.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        echoServer.start();
        try {
            HttpModelProvider provider = new HttpModelProvider(
                    "http://127.0.0.1:" + echoServer.getAddress().getPort()
                            + "/v1/chat/completions",
                    "test-key", "test-model");

            ModelResponse response = provider.complete(ModelRequest.of("test-model", "你好"));

            assertThat(response.text())
                    .as("输出文本必须取自 choices[0].message.content —— 取到别处的 content 会让答案安静地出错")
                    .isEqualTo("真正的模型回答");
            assertThat(response.finishReason()).isEqualTo("stop");
        } finally {
            echoServer.stop(0);
        }
    }

    @Test
    @DisplayName("HTTP 输出文本含括号与引号时仍能正确解析 —— 配平不得被字符串字面量带偏")
    void outputTextContainingBracesAndQuotesIsParsedCorrectly() throws IOException {
        String bodyWithCode = """
                {
                  "choices": [
                    {
                      "index": 0,
                      "message": {"role": "assistant", "content": "代码是 {\\"a\\": [1, 2]} 这样"},
                      "finish_reason": "stop"
                    }
                  ],
                  "usage": {"prompt_tokens": 1, "completion_tokens": 1}
                }
                """;
        HttpServer codeServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        codeServer.createContext("/v1/chat/completions", exchange -> {
            byte[] body = bodyWithCode.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        codeServer.start();
        try {
            HttpModelProvider provider = new HttpModelProvider(
                    "http://127.0.0.1:" + codeServer.getAddress().getPort()
                            + "/v1/chat/completions",
                    "test-key", "test-model");

            ModelResponse response = provider.complete(ModelRequest.of("test-model", "你好"));

            assertThat(response.text())
                    .as("字符串里的括号不参与配平 —— 否则片段会在半途截断")
                    .isEqualTo("代码是 {\"a\": [1, 2]} 这样");
        } finally {
            codeServer.stop(0);
        }
    }
}
