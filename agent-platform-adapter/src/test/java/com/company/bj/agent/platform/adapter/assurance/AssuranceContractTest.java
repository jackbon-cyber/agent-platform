package com.company.bj.agent.platform.adapter.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.bj.agent.platform.adapter.audit.local.LocalAuditSinkAdapter;
import com.company.bj.agent.platform.adapter.contract.AssuranceContract;
import com.company.bj.agent.platform.adapter.eval.local.LocalEvalDatasetAdapter;
import com.company.bj.agent.platform.adapter.eval.local.RuleEvalJudgeAdapter;
import com.company.bj.agent.platform.adapter.metrics.local.LocalMetricsSourceAdapter;
import com.company.bj.agent.platform.spi.audit.AuditSinkPort;
import com.company.bj.agent.platform.spi.eval.EvalDatasetPort;
import com.company.bj.agent.platform.spi.eval.EvalJudgePort;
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
 * 保障层端口的契约测试运行器 —— 把<b>全部</b>实现喂进同一组契约断言。
 *
 * <p><b>为什么审计、评估、指标三类放在同一个运行器里</b>：
 * 三者的断言量都不大，拆成三个运行器会让「套件」这个概念显得笨重；
 * 而它们共享同一条主张 ——
 * <b>「不可篡改、不可沉默、有据可查」</b>。
 * 同一个运行器让这条主张的落点一目了然。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AssuranceContractTest {

    @ParameterizedTest(name = "审计落地契约 · {0}")
    @MethodSource("auditSinkImplementations")
    @DisplayName("契约 全部审计落地实现通过同一组契约断言")
    void everyAuditSinkImplementationPassesTheSameContract(
            String implementationName, Supplier<AuditSinkPort> sinkFactory) {
        AssuranceContract.verifyAuditSink(sinkFactory);
    }

    @ParameterizedTest(name = "评估数据集契约 · {0}")
    @MethodSource("evalDatasetImplementations")
    @DisplayName("契约 全部评估数据集实现通过同一组契约断言")
    void everyEvalDatasetImplementationPassesTheSameContract(
            String implementationName, Supplier<EvalDatasetPort> datasetFactory) {
        AssuranceContract.verifyEvalDataset(datasetFactory);
    }

    @ParameterizedTest(name = "评估判定器契约 · {0}")
    @MethodSource("evalJudgeImplementations")
    @DisplayName("契约 全部评估判定器实现通过同一组契约断言")
    void everyEvalJudgeImplementationPassesTheSameContract(
            String implementationName, Supplier<EvalJudgePort> judgeFactory) {
        AssuranceContract.verifyEvalJudge(judgeFactory);
    }

    @ParameterizedTest(name = "指标采集契约 · {0}")
    @MethodSource("metricsImplementations")
    @DisplayName("契约 全部指标采集实现通过同一组契约断言")
    void everyMetricsImplementationPassesTheSameContract(
            String implementationName, Supplier<AssuranceContract.MetricsFixture> fixtureFactory) {
        AssuranceContract.verifyMetrics(fixtureFactory);
    }

    @Test
    @DisplayName("契约 样本必填项缺失时被拒绝")
    void blankSampleFieldsAreRejected() {
        AssuranceContract.blankVersionSampleIsRejected();
    }

    @Test
    @DisplayName("契约 判定分数超出归一化区间时被拒绝")
    void judgeScoreMustStayWithinNormalizedRange() {
        AssuranceContract.scoreMustStayWithinNormalizedRange();
    }

    /**
     * 全部审计落地实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> auditSinkImplementations() {
        return Stream.of(Arguments.of(
                "LocalAuditSinkAdapter（降级实现）",
                (Supplier<AuditSinkPort>) LocalAuditSinkAdapter::new));
    }

    /**
     * 全部评估数据集实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> evalDatasetImplementations() {
        return Stream.of(Arguments.of(
                "LocalEvalDatasetAdapter（降级实现）",
                (Supplier<EvalDatasetPort>) LocalEvalDatasetAdapter::new));
    }

    /**
     * 全部评估判定器实现。
     *
     * @return 实现清单
     */
    Stream<Arguments> evalJudgeImplementations() {
        return Stream.of(Arguments.of(
                "RuleEvalJudgeAdapter（降级实现）",
                (Supplier<EvalJudgePort>) RuleEvalJudgeAdapter::new));
    }

    /**
     * 全部指标采集实现。
     *
     * <p><b>为什么写入函数与实现实例必须绑成一对</b>：
     * 指标采集端口是<b>只读</b>的 ——
     * 「写入」是实现侧的额外能力（本地指标出口），
     * 契约套件据此驱动「有数据」的场景，而不把写入塞进端口签名。
     * 若两者各建一份，写入的数据会落在另一个实例里，
     * 被断言的实例永远读不到 ——
     * 那条断言就变成了一句空话。
     *
     * @return 实现清单
     */
    Stream<Arguments> metricsImplementations() {
        return Stream.of(Arguments.of(
                "LocalMetricsSourceAdapter（降级实现）",
                (Supplier<AssuranceContract.MetricsFixture>) () -> {
                    LocalMetricsSourceAdapter instance = new LocalMetricsSourceAdapter();
                    return new AssuranceContract.MetricsFixture(instance, instance::record);
                }));
    }
}
