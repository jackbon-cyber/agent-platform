package io.github.itaudio.agentplatform.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 消息事实、调用流水与恢复快照的规则守卫。
 */
class ExecutionFactsTest {

    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    // ---- 消息事实 -------------------------------------------------------------------

    @Test
    @DisplayName("消息必须能回答「谁说的、什么类型」")
    void messageCarriesSenderAndKind() {
        Message message = new Message("msg-1", "tenant-1", "session-1", "ins-1", 1L,
                MessageSenderType.USER, MessageKind.TEXT, "{\"text\":\"你好\"}", NOW);

        assertThat(message.fromUser()).isTrue();
        assertThat(message.kind()).isEqualTo(MessageKind.TEXT);
    }

    @Test
    @DisplayName("空载荷与缺失发送方被拒绝")
    void messageRejectsBlankPayloadAndMissingSender() {
        assertThatThrownBy(() -> new Message("msg-1", "tenant-1", "session-1", null, 1L,
                MessageSenderType.USER, MessageKind.TEXT, "", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("载荷");
        assertThatThrownBy(() -> new Message("msg-1", "tenant-1", "session-1", null, 1L,
                null, MessageKind.TEXT, "{}", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("发送方");
    }

    // ---- 调用流水 -------------------------------------------------------------------

    @Test
    @DisplayName("幂等键跨重试稳定 —— attempt 不参与组成")
    void idempotencyKeyIsStableAcrossAttempts() {
        ToolCallRecord first = record(1);
        ToolCallRecord second = first.nextAttempt(NOW);

        assertThat(second.attempt()).isEqualTo(2);
        assertThat(second.idempotencyKey())
                .as("重试必须命中同一个键，否则唯一约束拦不住重复副作用")
                .isEqualTo(first.idempotencyKey());
    }

    @Test
    @DisplayName("幂等键含租户，跨租户不互相拦截")
    void idempotencyKeyIncludesTenant() {
        String tenantA = ToolCallRecord.idempotencyKeyOf(
                "tenant-a", "session-1", "ins-1", "step-1", "tool-email");
        String tenantB = ToolCallRecord.idempotencyKeyOf(
                "tenant-b", "session-1", "ins-1", "step-1", "tool-email");

        assertThat(tenantA).isNotEqualTo(tenantB);
    }

    @Test
    @DisplayName("超时与未知都不允许自动重放，只有失败允许")
    void onlyFailedAllowsAutomaticReplay() {
        assertThat(ToolCallStatus.TIMEOUT.allowsAutomaticReplay()).isFalse();
        assertThat(ToolCallStatus.UNKNOWN.allowsAutomaticReplay()).isFalse();
        assertThat(ToolCallStatus.SUCCESS.allowsAutomaticReplay()).isFalse();
        assertThat(ToolCallStatus.FAILED.allowsAutomaticReplay()).isTrue();
    }

    @Test
    @DisplayName("终结后的迟到结果不得改写主记录")
    void lateResultCannotRewriteFinalRecord() {
        ToolCallRecord done = record(1).complete(ToolCallStatus.SUCCESS, "{\"ok\":true}", NOW);

        assertThatThrownBy(() -> done.complete(ToolCallStatus.FAILED, "{}", NOW))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("迟到");
    }

    @Test
    @DisplayName("回写结果必须是终结状态")
    void completionMustBeFinalStatus() {
        assertThatThrownBy(() -> record(1).complete(ToolCallStatus.RUNNING, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- 恢复快照 -------------------------------------------------------------------

    @Test
    @DisplayName("快照的集合字段是不可变副本")
    void snapshotCopiesCollections() {
        Map<String, String> vars = new HashMap<>();
        vars.put("orderId", "A-1");
        Set<String> pending = new HashSet<>();
        pending.add("call-1");

        AgentStateSnapshot snapshot = snapshot(vars, pending);
        vars.put("orderId", "changed");
        pending.add("call-2");

        assertThat(snapshot.businessVariables()).containsEntry("orderId", "A-1");
        assertThat(snapshot.pendingCallIds()).containsExactly("call-1");
    }

    @Test
    @DisplayName("推进检查点版本递增，游标不可回退")
    void advanceBumpsCheckpointAndRejectsCursorRegression() {
        AgentStateSnapshot snapshot = snapshot(Map.of(), Set.of());

        AgentStateSnapshot next = snapshot.advance(2, Map.of("k", "v"), Set.of("call-1"), NOW);

        assertThat(next.checkpointVersion()).isEqualTo(snapshot.checkpointVersion() + 1);
        assertThat(next.planCursor()).isEqualTo(2);
        assertThatThrownBy(() -> next.advance(1, Map.of(), Set.of(), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不可回退");
    }

    @Test
    @DisplayName("检查点版本不能为负")
    void checkpointVersionCannotBeNegative() {
        assertThatThrownBy(() -> new AgentStateSnapshot(
                "snap-1", "tenant-1", "session-1", "ins-1", 0, Map.of(), Set.of(), -1L, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("检查点版本");
    }

    /**
     * 构造一条调用流水。
     *
     * @param attempt 尝试次数
     * @return 流水
     */
    private static ToolCallRecord record(int attempt) {
        return new ToolCallRecord(
                "rec-1", "tenant-1", "session-1", "ins-1", "step-1", "tool-email",
                attempt, "{\"to\":\"boss\"}", null, ToolCallStatus.RUNNING, NOW.plusSeconds(30),
                0L, NOW, NOW);
    }

    /**
     * 构造一份快照。
     *
     * @param vars    业务变量
     * @param pending 待处理调用
     * @return 快照
     */
    private static AgentStateSnapshot snapshot(Map<String, String> vars, Set<String> pending) {
        return new AgentStateSnapshot(
                "snap-1", "tenant-1", "session-1", "ins-1", 0, vars, pending, 0L, NOW);
    }
}
