package io.github.itaudio.agentplatform.adapter.model;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.ModelProviderContract;
import io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider;
import io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 模型提供方端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条，
 * 它就自动受 {@link ModelProviderContract} 的全部断言约束。
 *
 * <p><b>为什么 HTTP 实现用 JDK 内置 {@link HttpServer} 起真实服务端</b>：
 * 断言「真实 HTTP 往返」才有意义 ——
 * mock 掉 HTTP 客户端就等于把「协议是否说得通」这一段验证删掉了，
 * 而协议恰恰是这个实现最可能出错的地方。
 * 用 JDK 自带的 {@code com.sun.net.httpserver} 起真实服务端，
 * 不引入任何第三方依赖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ModelProviderContractTest {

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
                HttpModelProvider.IMPLEMENTATION_ID,
                FixedResponseModelProvider.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("model.provider", implementationId);
        }
    }

    /** 服务端返回的固定响应体 —— OpenAI 兼容协议形态。 */
    private static final String RESPONSE_BODY = """
            {
              "id": "chatcmpl-contract",
              "object": "chat.completion",
              "created": 1700000000,
              "model": "contract-model",
              "choices": [
                {
                  "index": 0,
                  "message": {"role": "assistant", "content": "契约测试响应"},
                  "finish_reason": "stop"
                }
              ],
              "usage": {"prompt_tokens": 11, "completion_tokens": 7, "total_tokens": 18}
            }
            """;

    /** 服务端监听端口 —— 0 表示由系统分配空闲端口。 */
    private HttpServer server;

    /** 服务端的实际基址。 */
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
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

    @ParameterizedTest(name = "模型提供方契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部模型提供方实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<ModelProviderPort> providerFactory) {
        ModelProviderContract.verify(providerFactory);
    }

    /**
     * 全部模型提供方实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "FixedResponseModelProvider（降级实现）",
                        (Supplier<ModelProviderPort>) FixedResponseModelProvider::new),
                Arguments.of(
                        "HttpModelProvider（生产实现）",
                        (Supplier<ModelProviderPort>) () -> new HttpModelProvider(
                                baseUrl + "/v1/chat/completions",
                                "contract-key",
                                "contract-model")));
    }
}
