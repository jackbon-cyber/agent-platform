package io.github.itaudio.agentplatform.spi.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 评估样本导出的守卫。
 *
 * <p>守的是：未知态不得被当成可比较样本、默认脱敏、回归比较能识别「什么都没测」。
 */
class EvalSampleFactoryTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    /**
     * 构造一条调用流水。
     *
     * @param recordId 流水标识
     * @param status   状态
     * @param input    入参
     * @param output   出参
     * @return 调用流水
     */
    private static ToolCallRecord call(
            String recordId, ToolCallStatus status, String input, String output) {
        return new ToolCallRecord(
                recordId, "tenant-a", "session-1", "instruction-1", "step-1", "order:query",
                1, input, output, status, null, 0L, NOW, NOW);
    }

    @Test
    @DisplayName("未知与超时不被导出 —— 它们连「实际结果」都答不上")
    void unknownAndTimeoutAreExcluded() {
        List<EvalSample> samples = EvalSampleFactory.fromCalls(List.of(
                call("c-success", ToolCallStatus.SUCCESS, "{\"id\":1}", "{\"ok\":true}"),
                call("c-unknown", ToolCallStatus.UNKNOWN, "{\"id\":2}", null),
                call("c-timeout", ToolCallStatus.TIMEOUT, "{\"id\":3}", null),
                call("c-failed", ToolCallStatus.FAILED, "{\"id\":4}", "{\"error\":\"boom\"}")));

        assertThat(samples).extracting(EvalSample::sampleId)
                .as("把「我们不知道」当成期望值写进样本，会让回归集永远通过")
                .containsExactly("sample-c-success", "sample-c-failed");
    }

    @Test
    @DisplayName("成功的样本没有失败原因，失败的样本有")
    void failureReasonReflectsStatus() {
        List<EvalSample> samples = EvalSampleFactory.fromCalls(List.of(
                call("c-success", ToolCallStatus.SUCCESS, "{}", "ok"),
                call("c-failed", ToolCallStatus.FAILED, "{}", "boom")));

        assertThat(samples.get(0).failureReason()).isNull();
        assertThat(samples.get(1).failureReason()).contains("FAILED");
    }

    @Test
    @DisplayName("默认对输入脱敏：敏感字段的值不以原文出现")
    void inputIsRedactedByDefault() {
        List<EvalSample> samples = EvalSampleFactory.fromCalls(List.of(
                call("c-1", ToolCallStatus.SUCCESS,
                        "{\"password\":\"hunter2\",\"orderId\":\"42\"}", "ok")));

        assertThat(samples.get(0).input())
                .as("样本长期保存，原样落盘等于把隐私复制到第二个地方")
                .doesNotContain("hunter2")
                .contains(RedactionPolicy.MASK);
    }

    @Test
    @DisplayName("短文本不被压缩，非敏感字段原样保留")
    void shortTextKeepsNonSensitiveFields() {
        // 默认为非原文模式：超过首尾阈值的长文本会被压缩成「首…尾#哈希」，
        // 字段名可能落在被丢弃的中间段。短文本不受此影响。
        String recorded = RedactionPolicy.defaults().forText("{\"orderId\":\"42\"}");

        assertThat(recorded).contains("orderId").contains("42");
    }

    @Test
    @DisplayName("显式要求原文时才记录原文，并带原文标记")
    void rawRecordingIsExplicitAndMarked() {
        List<EvalSample> samples = EvalSampleFactory.fromCalls(
                List.of(call("c-1", ToolCallStatus.SUCCESS, "{\"note\":\"abc\"}", "ok")),
                RedactionPolicy.recordingRaw());

        assertThat(samples.get(0).input()).startsWith(RedactionPolicy.RAW_MARKER);
    }

    @Test
    @DisplayName("同一流水只导一次")
    void duplicateRecordsYieldOneSample() {
        ToolCallRecord record = call("c-1", ToolCallStatus.SUCCESS, "{}", "ok");
        List<EvalSample> samples = EvalSampleFactory.fromCalls(List.of(record, record));

        assertThat(samples)
                .as("重复样本会让回归分数被同一个用例反复加权")
                .hasSize(1);
    }

    @Test
    @DisplayName("回归比较：通过数下降才算退步")
    void regressionComparesAgainstBaselineNotZeroFailures() {
        EvalReport baseline = new EvalReport(4, 3, Map.of("s4", "已知失败"));
        EvalReport same = new EvalReport(4, 3, Map.of("s4", "已知失败"));
        EvalReport worse = new EvalReport(4, 2, Map.of("s3", "新失败", "s4", "已知失败"));

        assertThat(EvalSampleFactory.regressionOf(same, baseline))
                .as("回归集本来就有已知失败，要求零失败会让门禁永远是红的")
                .isEmpty();
        assertThat(EvalSampleFactory.regressionOf(worse, baseline))
                .isPresent()
                .get().asString().contains("通过数下降");
    }

    @Test
    @DisplayName("没有样本不是「没退步」")
    void noSamplesIsNotAPass() {
        EvalReport empty = EvalReport.score(Set.of());
        EvalReport baseline = new EvalReport(2, 2, Map.of());

        assertThat(EvalSampleFactory.regressionOf(empty, baseline))
                .as("什么都没测不能当成通过")
                .isPresent();
        assertThat(EvalSampleFactory.regressionOf(baseline, empty)).isPresent();
    }

    @Test
    @DisplayName("参数校验")
    void rejectsNullArguments() {
        assertThatThrownBy(() -> EvalSampleFactory.fromCalls(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("调用流水");
        assertThatThrownBy(() -> EvalSampleFactory.regressionOf(null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("报告");
    }
}
