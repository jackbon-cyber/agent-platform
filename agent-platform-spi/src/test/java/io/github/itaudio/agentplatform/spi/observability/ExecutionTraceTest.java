package io.github.itaudio.agentplatform.spi.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 追踪与度量的守卫。
 *
 * <p>守两件事：跨度能定位慢步骤；未知与超时不被并进失败。
 */
class ExecutionTraceTest {

    /** 起点。 */
    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("能定位最慢的一步")
    void locatesSlowestSpan() {
        ExecutionTrace trace = new ExecutionTrace("trace-1", List.of(
                span("s1", null, "step-1", T0, T0.plusMillis(100), ToolCallStatus.SUCCESS),
                span("s2", "s1", "step-2", T0.plusMillis(100), T0.plusMillis(900),
                        ToolCallStatus.SUCCESS),
                span("s3", "s1", "step-3", T0.plusMillis(900), T0.plusMillis(1000),
                        ToolCallStatus.SUCCESS)));

        assertThat(trace.slowestSpan()).get()
                .extracting(ExecutionSpan::stepId)
                .isEqualTo("step-2");
        assertThat(trace.totalDuration()).isEqualTo(Duration.ofMillis(1000));
        assertThat(trace.hasFailure()).isFalse();
    }

    @Test
    @DisplayName("失败步骤被列出")
    void listsFailedSpans() {
        ExecutionTrace trace = new ExecutionTrace("trace-1", List.of(
                span("s1", null, "step-1", T0, T0.plusMillis(100), ToolCallStatus.SUCCESS),
                span("s2", "s1", "step-2", T0.plusMillis(100), T0.plusMillis(200),
                        ToolCallStatus.UNKNOWN)));

        assertThat(trace.failedSpans()).extracting(ExecutionSpan::stepId)
                .containsExactly("step-2");
        assertThat(trace.hasFailure()).isTrue();
    }

    @Test
    @DisplayName("提示词版本被去重收集")
    void collectsPromptVersions() {
        ExecutionTrace trace = new ExecutionTrace("trace-1", List.of(
                new ExecutionSpan("s1", null, "step-1", "tool-x", "prompt-v3",
                        T0, T0.plusMillis(10), ToolCallStatus.SUCCESS),
                new ExecutionSpan("s2", "s1", "step-2", null, "prompt-v3",
                        T0, T0.plusMillis(10), ToolCallStatus.SUCCESS),
                new ExecutionSpan("s3", "s1", "step-3", null, "prompt-v4",
                        T0, T0.plusMillis(10), ToolCallStatus.SUCCESS)));

        assertThat(trace.promptVersionIds()).containsExactlyInAnyOrder("prompt-v3", "prompt-v4");
    }

    @Test
    @DisplayName("结束早于开始的跨度被拒绝")
    void rejectsInvalidInterval() {
        assertThatThrownBy(() -> span("s1", null, "step-1", T0, T0.minusMillis(1),
                ToolCallStatus.SUCCESS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("结束时刻");
    }

    @Test
    @DisplayName("未知与超时不并入失败")
    void unknownAndTimeoutAreNotFailures() {
        ExecutionMetrics metrics = new ExecutionMetrics(
                10, 2, 3, 4, 1, 5, List.of(Duration.ofMillis(10), Duration.ofMillis(30)));

        assertThat(metrics.failed()).as("失败只算可确认失败").isEqualTo(2);
        assertThat(metrics.unknown()).isEqualTo(3);
        assertThat(metrics.timedOut()).isEqualTo(4);
        assertThat(metrics.needsAttention()).as("未知 + 超时").isEqualTo(7);
        assertThat(metrics.concluded()).isEqualTo(12);
    }

    @Test
    @DisplayName("无样本时成功率与分位都明确为空而不是零")
    void emptySamplesAreExplicit() {
        ExecutionMetrics empty = ExecutionMetrics.empty();

        assertThat(empty.successRate()).isNaN();
        assertThat(empty.medianDuration()).isEmpty();
        assertThat(empty.p95Duration()).isEmpty();
        assertThat(empty.durationPercentile(1.0)).isEmpty();
    }

    @Test
    @DisplayName("分位计算正确")
    void percentilesAreCorrect() {
        ExecutionMetrics metrics = new ExecutionMetrics(0, 0, 0, 0, 0, 0,
                List.of(Duration.ofMillis(10), Duration.ofMillis(20),
                        Duration.ofMillis(30), Duration.ofMillis(40)));

        assertThat(metrics.medianDuration()).get().isEqualTo(Duration.ofMillis(20));
        assertThat(metrics.p95Duration()).get().isEqualTo(Duration.ofMillis(40));
    }

    @Test
    @DisplayName("分位越界被拒绝")
    void invalidPercentileIsRejected() {
        assertThatThrownBy(() -> ExecutionMetrics.empty().durationPercentile(0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ExecutionMetrics.empty().durationPercentile(1.5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造跨度。
     *
     * @param spanId   跨度标识
     * @param parent   父跨度
     * @param stepId   步骤标识
     * @param start    开始
     * @param end      结束
     * @param status   状态
     * @return 跨度
     */
    private static ExecutionSpan span(
            String spanId, String parent, String stepId,
            Instant start, Instant end, ToolCallStatus status) {
        return new ExecutionSpan(spanId, parent, stepId, "tool-x", null, start, end, status);
    }
}
