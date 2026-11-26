package io.github.itaudio.agentplatform.adapter.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.config.file.FileConfigAdapter;
import io.github.itaudio.agentplatform.adapter.config.http.HttpConfigSourceAdapter;
import io.github.itaudio.agentplatform.adapter.contract.ConfigSourceContract;
import io.github.itaudio.agentplatform.adapter.contract.ContractHttpServer;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.spi.config.AiConfigSourcePort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 配置来源端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条 ——
 * 它就自动受 {@link ConfigSourceContract} 的全部断言约束。
 *
 * <p><b>生产实现走真实 HTTP 往返</b>：
 * HTTP 实现的正确性恰恰在「协议是否说得通」这一段 ——
 * mock 掉 HTTP 客户端等于把这段验证删掉了。
 * 用 JDK 内置 {@code HttpServer} 起真实服务端，不引入任何第三方依赖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConfigSourceContractTest {

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        ContractVerificationRegistry.markVerified(
                "config.source", FileConfigAdapter.IMPLEMENTATION_ID);
        ContractVerificationRegistry.markVerified(
                "config.source", HttpConfigSourceAdapter.IMPLEMENTATION_ID);
    }

    /** 临时目录 —— 配置文件建在它下面。 */
    @TempDir
    private Path temporaryDirectory;

    /** 配置中心桩服务端。 */
    private ContractHttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new ContractHttpServer()
                .respond("/config", "{\"data\":{\"contract.key\":\"contract-value\"}}");
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @ParameterizedTest(name = "配置来源契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部配置来源实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<AiConfigSourcePort> sourceFactory) {
        ConfigSourceContract.verify(sourceFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        ConfigSourceContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    @Test
    @DisplayName("契约 变更事件必填项缺失时被拒绝")
    void changeEventRejectsMissingFields() {
        ConfigSourceContract.changeEventRejectsMissingFields();
    }

    /**
     * 全部配置来源实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.sourceFactory()));
    }

    /**
     * 全部配置来源实现条目 —— 参数化运行与清单级断言共用的<b>单一来源</b>。
     *
     * @return 实现条目清单
     */
    private List<ConfigSourceContract.Implementation> implementationEntries() {
        return List.of(
                new ConfigSourceContract.Implementation(
                        "FileConfigAdapter（降级实现）",
                        (Supplier<AiConfigSourcePort>) () -> new FileConfigAdapter(
                                writeConfigFile(), java.util.Map.of(
                                        "AI_CONTRACT_KEY", ConfigSourceContract.VALUE))),
                new ConfigSourceContract.Implementation(
                        "HttpConfigSourceAdapter（生产实现）",
                        (Supplier<AiConfigSourcePort>) () -> new HttpConfigSourceAdapter(
                                server.baseUri())));
    }

    /**
     * 写出一份契约测试用的配置文件。
     *
     * @return 配置文件路径
     */
    private Path writeConfigFile() {
        try {
            Path file = temporaryDirectory.resolve(
                    "config-" + java.util.UUID.randomUUID() + ".properties");
            Files.writeString(file, "# 契约测试配置\n"
                    + ConfigSourceContract.KEY + "=" + ConfigSourceContract.VALUE + "\n");
            return file;
        } catch (IOException exception) {
            throw new IllegalStateException("契约测试配置文件写入失败", exception);
        }
    }
}
