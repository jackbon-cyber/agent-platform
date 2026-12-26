package io.github.itaudio.agentplatform.adapter.execution.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.recovery.LateArrivalHandler;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 迟到事实处置的守卫。
 *
 * <p>守的是「终态不可逆」：
 * 已取消的会话不能因为一条迟到回调而复活，
 * 已有结论的调用不能被迟到结果改写。
 */
class LateArrivalHandlerTest {

    /** 固定时钟。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    @Test
    @DisplayName("迟到回调只留痕，不改会话状态")
    void lateCallbackOnlyLeavesTrace() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        AgentSession terminated = session(SessionState.CANCELLED);
        store.createSession(terminated);
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);

        LateArrivalHandler.LateArrivalOutcome outcome = handler.handleLateToolCallback(
                terminated, "rec-1", "{\"sent\":true}", 1L);

        assertThat(outcome).isEqualTo(LateArrivalHandler.LateArrivalOutcome.RECORDED_ONLY);
        assertThat(store.findSession(terminated.sessionId()))
                .get()
                .extracting(AgentSession::state)
                .as("终态不得被迟到事实改变")
                .isEqualTo(SessionState.CANCELLED);
        assertThat(store.listMessages(terminated.sessionId(), 0L, 10))
                .as("迟到事实必须留痕以供审计")
                .hasSize(1);
    }

    @Test
    @DisplayName("活跃会话的迟到回调交给正常路径")
    void activeSessionIsNotLate() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        AgentSession active = session(SessionState.ACTIVE);
        store.createSession(active);
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);

        assertThat(handler.handleLateToolCallback(active, "rec-1", "{}", 1L))
                .isEqualTo(LateArrivalHandler.LateArrivalOutcome.NOT_LATE);
        assertThat(store.listMessages(active.sessionId(), 0L, 10)).isEmpty();
    }

    @Test
    @DisplayName("终态会话拒绝写入新检查点")
    void terminalSessionRejectsCheckpoint() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        AgentSession failed = session(SessionState.FAILED);
        store.createSession(failed);
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);

        boolean accepted = handler.handleLateCheckpoint(failed, snapshot(failed.sessionId()));

        assertThat(accepted).isFalse();
        assertThat(store.latestSnapshot(failed.sessionId(), "ins-1")).isEmpty();
    }

    @Test
    @DisplayName("活跃会话接受检查点")
    void activeSessionAcceptsCheckpoint() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        AgentSession active = session(SessionState.ACTIVE);
        store.createSession(active);
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);

        assertThat(handler.handleLateCheckpoint(active, snapshot(active.sessionId()))).isTrue();
        assertThat(store.latestSnapshot(active.sessionId(), "ins-1")).isPresent();
    }

    @Test
    @DisplayName("终态会话不应用迟到调用结果")
    void terminalSessionDoesNotApplyCallResult() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);

        assertThat(handler.handleLateCallResult(session(SessionState.TERMINATED), runningCall()))
                .isFalse();
    }

    @Test
    @DisplayName("已有结论的调用不被迟到结果改写")
    void concludedCallIsNotOverwritten() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        LateArrivalHandler handler = new LateArrivalHandler(store, CLOCK);
        ToolCallRecord success = new ToolCallRecord(
                "rec-1", "tenant-1", "session-1", "ins-1", "step-1", "tool-x", 1,
                "{}", "{}", ToolCallStatus.SUCCESS, null, 0L,
                Instant.parse("2026-12-14T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"));

        assertThat(handler.handleLateCallResult(session(SessionState.ACTIVE), success)).isFalse();
    }

    @Test
    @DisplayName("会话聚合根本身拒绝从终态迁移")
    void aggregateRejectsTransitionFromTerminal() {
        AgentSession cancelled = session(SessionState.CANCELLED);

        assertThatThrownBy(() -> cancelled.withState(SessionState.ACTIVE, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("终态");
    }

    // ---- 辅助 -----------------------------------------------------------------------

    /**
     * 构造会话。
     *
     * @param state 状态
     * @return 会话
     */
    private static AgentSession session(SessionState state) {
        Instant now = Instant.parse("2026-12-14T00:00:00Z");
        return new AgentSession(
                "tenant-1", "session-1", "agent-x", "1.0.0", "user-1",
                state, now, state.isTerminal() ? now : null, 0L);
    }

    /**
     * 构造快照。
     *
     * @param sessionId 会话标识
     * @return 快照
     */
    private static AgentStateSnapshot snapshot(String sessionId) {
        return new AgentStateSnapshot(
                "snap-1", "tenant-1", sessionId, "ins-1", 1, Map.of(), Set.of(), 1L,
                Instant.parse("2026-12-14T00:00:00Z"));
    }

    /**
     * 构造运行中的调用。
     *
     * @return 流水
     */
    private static ToolCallRecord runningCall() {
        return new ToolCallRecord(
                "rec-1", "tenant-1", "session-1", "ins-1", "step-1", "tool-x", 1,
                "{}", null, ToolCallStatus.RUNNING, null, 0L,
                Instant.parse("2026-12-14T00:00:00Z"), Instant.parse("2026-12-14T00:00:00Z"));
    }
}
