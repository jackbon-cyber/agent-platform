package io.github.itaudio.agentplatform.spi.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 追踪采集器的守卫。
 *
 * <p>守两件事：有执行就一定有追踪；追踪里不含入参与输出。
 */
class ExecutionTraceCollectorTest {

    /** 起点。 */
    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("由流水聚合出带父子结构的追踪")
    void aggregatesCallsIntoHierarchy() {
        List<ToolCallRecord> calls = List.of(
                call("rec-1", "step-1", ToolCallStatus.SUCCESS, T0, T0.plusMillis(100)),
                call("rec-2", "step-2", ToolCallStatus.SUCCESS, T0.plusMillis(100),
                        T0.plusMillis(400)));

        ExecutionTrace trace = ExecutionTraceCollector.fromCalls("trace-1", calls, "prompt-v7");

        assertThat(trace.spans()).hasSize(2);
        assertThat(trace.spans().get(0).isRoot()).isTrue();
        assertThat(trace.spans().get(1).parentSpanId())
                .isEqualTo(trace.spans().get(0).spanId());
        assertThat(trace.slowestSpan()).get()
                .extracting(ExecutionSpan::stepId)
                .isEqualTo("step-2");
        assertThat(trace.promptVersionIds()).containsExactly("prompt-v7");
    }

    @Test
    @DisplayName("跨度不含入参与输出")
    void spansCarryNoPayload() {
        ToolCallRecord withPayload = new ToolCallRecord(
                "rec-1", "tenant-1", "session-1", "ins-1", "step-1", "tool-x", 1,
                "{\"secretInput\":\"敏感入参\"}", "{\"secretOutput\":\"敏感输出\"}",
                ToolCallStatus.SUCCESS, null, 0L, T0, T0.plusMillis(10));

        ExecutionTrace trace = ExecutionTraceCollector.fromCalls(
                "trace-1", List.of(withPayload), null);

        assertThat(trace.spans().toString())
                .as("跨度只带元数据，绝不带内容")
                .doesNotContain("敏感入参")
                .doesNotContain("敏感输出");
    }

    @Test
    @DisplayName("无流水时得到空追踪而不是异常")
    void emptyCallsYieldEmptyTrace() {
        ExecutionTrace trace = ExecutionTraceCollector.fromCalls("trace-1", List.of(), null);

        assertThat(trace.spans()).isEmpty();
        assertThat(trace.hasFailure()).isFalse();
    }

    /**
     * 构造流水。
     *
     * @param recordId 流水标识
     * @param stepId   步骤标识
     * @param status   状态
     * @param created  创建时刻
     * @param updated  更新时刻
     * @return 流水
     */
    private static ToolCallRecord call(
            String recordId, String stepId, ToolCallStatus status,
            Instant created, Instant updated) {
        return new ToolCallRecord(
                recordId, "tenant-1", "session-1", "ins-1", stepId, "tool-x", 1,
                "{}", "{}", status, null, 0L, created, updated);
    }
}
