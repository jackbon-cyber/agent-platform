package io.github.itaudio.agentplatform.spi.execution.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 续跑计划的守卫。
 *
 * <p>守的是「不重跑已成功的步骤」：这是恢复语义里唯一不可妥协的一条。
 */
class ResumePlanTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    /** 计划步骤。 */
    private static final List<String> PLAN = List.of("step-1", "step-2", "step-3", "step-4");

    @Test
    @DisplayName("已成功的步骤不出现在待续列表")
    void completedStepsAreExcluded() {
        List<ToolCallRecord> calls = List.of(
                call("rec-1", "step-1", ToolCallStatus.SUCCESS),
                call("rec-2", "step-2", ToolCallStatus.SUCCESS));

        ResumePlan plan = ResumePlan.derive(null, calls, PLAN);

        assertThat(plan.completedStepIds()).containsExactlyInAnyOrder("step-1", "step-2");
        assertThat(plan.resumableStepIds())
                .as("绝不重跑已成功步骤")
                .containsExactly("step-3", "step-4");
    }

    @Test
    @DisplayName("检查点落后于事实时以流水为准")
    void flowWinsOverStaleCheckpoint() {
        // 检查点说只完成了 1 步，但流水显示前 2 步都成功了。
        AgentStateSnapshot stale = snapshot(1, 3L);
        List<ToolCallRecord> calls = List.of(
                call("rec-1", "step-1", ToolCallStatus.SUCCESS),
                call("rec-2", "step-2", ToolCallStatus.SUCCESS));

        ResumePlan plan = ResumePlan.derive(stale, calls, PLAN);

        assertThat(plan.planCursor()).as("取并集后游标前移").isEqualTo(2);
        assertThat(plan.resumableStepIds()).containsExactly("step-3", "step-4");
    }

    @Test
    @DisplayName("未知与超时被列为待处理而非已完成")
    void unknownAndTimeoutArePending() {
        List<ToolCallRecord> calls = List.of(
                call("rec-1", "step-1", ToolCallStatus.UNKNOWN),
                call("rec-2", "step-2", ToolCallStatus.TIMEOUT));

        ResumePlan plan = ResumePlan.derive(null, calls, PLAN);

        assertThat(plan.completedStepIds()).isEmpty();
        assertThat(plan.pendingCallIds()).containsExactlyInAnyOrder("rec-1", "rec-2");
    }

    @Test
    @DisplayName("没有检查点时以成功流水为准")
    void withoutCheckpointUsesCalls() {
        ResumePlan plan = ResumePlan.derive(
                null, List.of(call("rec-1", "step-1", ToolCallStatus.SUCCESS)), PLAN);

        assertThat(plan.source()).contains("无检查点");
        assertThat(plan.planCursor()).isEqualTo(1);
        assertThat(plan.hasWork()).isTrue();
    }

    @Test
    @DisplayName("全部完成时无待续工作")
    void nothingToResumeWhenAllDone() {
        List<ToolCallRecord> calls = PLAN.stream()
                .map(step -> call("rec-" + step, step, ToolCallStatus.SUCCESS))
                .toList();

        ResumePlan plan = ResumePlan.derive(null, calls, PLAN);

        assertThat(plan.hasWork()).isFalse();
        assertThat(plan.resumableStepIds()).isEmpty();
    }

    @Test
    @DisplayName("空计划被拒绝")
    void emptyPlanIsRejected() {
        assertThatThrownBy(() -> ResumePlan.derive(null, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("计划步骤");
    }

    // ---- 辅助 -----------------------------------------------------------------------

    /**
     * 构造一条调用流水。
     *
     * @param recordId 流水标识
     * @param stepId   步骤标识
     * @param status   状态
     * @return 流水
     */
    private static ToolCallRecord call(String recordId, String stepId, ToolCallStatus status) {
        return new ToolCallRecord(
                recordId, "tenant-1", "session-1", "ins-1", stepId, "tool-x", 1,
                "{}", status == ToolCallStatus.SUCCESS ? "{}" : null, status, null, 0L, NOW, NOW);
    }

    /**
     * 构造检查点。
     *
     * @param cursor  计划游标
     * @param version 检查点版本
     * @return 快照
     */
    private static AgentStateSnapshot snapshot(int cursor, long version) {
        return new AgentStateSnapshot(
                "snap-1", "tenant-1", "session-1", "ins-1", cursor,
                Map.of(), Set.of(), version, NOW);
    }
}
