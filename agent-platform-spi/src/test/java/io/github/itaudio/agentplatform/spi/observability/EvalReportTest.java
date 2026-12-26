package io.github.itaudio.agentplatform.spi.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 评估报告的守卫。
 *
 * <p>守的是「空样本不得被当成通过」：
 * 在一个从未运行过的样本集上放行质量门禁，比直接失败更危险。
 */
class EvalReportTest {

    @Test
    @DisplayName("空样本集的结论是无样本，不是通过")
    void emptySampleSetIsNotPass() {
        EvalReport report = EvalReport.score(Set.of());

        assertThat(report.verdict()).isEqualTo(EvalReport.Verdict.NO_SAMPLES);
        assertThat(report.acceptable())
                .as("空集合上「全部通过」逻辑为真，但工程上必须拒绝")
                .isFalse();
    }

    @Test
    @DisplayName("全部匹配才算通过")
    void allMatchedIsAccepted() {
        EvalReport report = EvalReport.score(Set.of(
                new EvalSample("s1", "trace-1", "step-1", "输入", "期望", "期望", null),
                new EvalSample("s2", "trace-1", "step-2", "输入", "期望", "期望", null)));

        assertThat(report.verdict()).isEqualTo(EvalReport.Verdict.ALL_PASSED);
        assertThat(report.acceptable()).isTrue();
        assertThat(report.passed()).isEqualTo(2);
    }

    @Test
    @DisplayName("部分失败时结论为失败并列出原因")
    void partialFailureListsReasons() {
        EvalReport report = EvalReport.score(Set.of(
                new EvalSample("s1", "trace-1", "step-1", "输入", "期望", "期望", null),
                new EvalSample("s2", "trace-1", "step-2", "输入", "期望", "实际",
                        "工具返回了不同的订单号")));

        assertThat(report.verdict()).isEqualTo(EvalReport.Verdict.HAS_FAILURES);
        assertThat(report.acceptable()).isFalse();
        assertThat(report.failures()).containsEntry("s2", "工具返回了不同的订单号");
    }

    @Test
    @DisplayName("未给原因时使用默认说明而不是空")
    void missingReasonGetsDefault() {
        EvalReport report = EvalReport.score(Set.of(
                new EvalSample("s1", "trace-1", "step-1", "输入", "期望", "实际", null)));

        assertThat(report.failures().get("s1")).isNotBlank();
    }

    @Test
    @DisplayName("不自洽的报告被拒绝")
    void inconsistentReportIsRejected() {
        assertThatThrownBy(() -> new EvalReport(2, 1, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("失败明细");
        assertThatThrownBy(() -> new EvalReport(1, 2, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("通过数");
    }

    @Test
    @DisplayName("样本必填校验")
    void sampleRequiresFields() {
        assertThatThrownBy(() -> new EvalSample(" ", "trace-1", "step-1", "输入", "", "", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("样本标识");
        assertThatThrownBy(() -> new EvalSample("s1", "trace-1", "step-1", "", "", "", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("输入");
    }
}
