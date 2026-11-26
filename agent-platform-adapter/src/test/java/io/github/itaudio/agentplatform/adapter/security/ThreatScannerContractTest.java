package io.github.itaudio.agentplatform.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractHttpServer;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.ThreatScannerContract;
import io.github.itaudio.agentplatform.adapter.security.http.HttpThreatScannerAdapter;
import io.github.itaudio.agentplatform.adapter.security.local.LocalThreatScannerAdapter;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import java.io.IOException;
import java.util.List;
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
 * 威胁扫描端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点</b>：
 * 新增一个实现只需在本类的 {@link #implementations()} 里加一条 ——
 * 它就自动受 {@link ThreatScannerContract} 的全部断言约束。
 *
 * <p><b>生产实现走真实 HTTP 往返</b>：
 * HTTP 实现的正确性恰恰在「协议是否说得通」这一段 ——
 * mock 掉 HTTP 客户端等于把这段验证删掉了。
 * 用 JDK 内置 HTTP 服务端起真实桩服务端，不引入任何第三方依赖。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ThreatScannerContractTest {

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
                LocalThreatScannerAdapter.IMPLEMENTATION_ID,
                HttpThreatScannerAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("security.threat", implementationId);
        }
    }

    /** 审计服务桩服务端。 */
    private ContractHttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        // 服务端按内容分支 —— 契约同时要求「安全内容放行」与「风险内容拒绝」，
        // 一律返回同一结论会让其中一条断言空转。
        server = new ContractHttpServer().respondByBody(
                "/scan",
                ThreatScannerContract.RISKY_CONTENT,
                """
                {"allowed": false, "reason": "命中敏感信息策略", "policyId": "policy-1"}""",
                """
                {"allowed": true, "reason": "未命中任何策略"}""");
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @ParameterizedTest(name = "威胁扫描契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部威胁扫描实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, Supplier<ThreatScannerPort> scannerFactory) {
        ThreatScannerContract.verify(scannerFactory);
    }

    @Test
    @DisplayName("契约 实现清单中同时存在降级实现与非降级实现")
    void implementationListContainsBothDegradedAndProductionImplementations() {
        ThreatScannerContract.implementationsMustIncludeBothDegradedAndProduction(
                implementationEntries());
    }

    @Test
    @DisplayName("契约 结论理由为空时被拒绝")
    void blankOutcomeReasonIsRejected() {
        ThreatScannerContract.blankOutcomeReasonIsRejected();
    }

    /**
     * 全部威胁扫描实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return implementationEntries().stream()
                .map(entry -> Arguments.of(entry.name(), entry.scannerFactory()));
    }

    /**
     * 全部威胁扫描实现条目 —— 参数化运行与清单级断言共用的<b>单一来源</b>。
     *
     * @return 实现条目清单
     */
    private List<ThreatScannerContract.Implementation> implementationEntries() {
        return List.of(
                new ThreatScannerContract.Implementation(
                        "LocalThreatScannerAdapter（降级实现）",
                        (Supplier<ThreatScannerPort>) LocalThreatScannerAdapter::new),
                new ThreatScannerContract.Implementation(
                        "HttpThreatScannerAdapter（生产实现）",
                        (Supplier<ThreatScannerPort>) () -> new HttpThreatScannerAdapter(
                                server.baseUri())));
    }
}
