package com.company.bj.agent.platform.adapter.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.bj.agent.platform.adapter.contract.ThreatScannerContract;
import com.company.bj.agent.platform.adapter.security.local.LocalThreatScannerAdapter;
import com.company.bj.agent.platform.spi.security.ThreatScannerPort;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;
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
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ThreatScannerContractTest {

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
                        (Supplier<ThreatScannerPort>) LocalThreatScannerAdapter::new));
    }
}
