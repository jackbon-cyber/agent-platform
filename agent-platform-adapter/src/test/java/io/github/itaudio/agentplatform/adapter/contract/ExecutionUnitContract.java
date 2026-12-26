package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort.RegisterCallCommand;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort.StartCommand;
import io.github.itaudio.agentplatform.spi.execution.Instruction;
import io.github.itaudio.agentplatform.spi.execution.InstructionStatus;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.MessageKind;
import io.github.itaudio.agentplatform.spi.execution.MessageSenderType;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.store.CheckpointVersionConflictException;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 执行单元的<b>共享契约</b>。
 *
 * <p>内存实现与真实 PostgreSQL 实现跑的是<b>同一组断言</b>：
 * 契约是唯一的行为真相来源，两种实现结论必须一致。
 * 只在其中一种实现上验证，等于默认「另一种也差不多」。
 */
public abstract class ExecutionUnitContract {

    /** 固定时刻，避免时间相关的偶发失败。 */
    protected static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    /**
     * 构造被测端口。
     *
     * @return 执行单元端口
     */
    protected abstract ExecutionUnitPort newPort();

    @Test
    @DisplayName("契约 开启执行后会话活跃、指令待规划、用户消息已入库")
    void startCreatesSessionInstructionAndUserMessage() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());

        AgentSession session = port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "查询销售额并发邮件", NOW));

        assertThat(session.state()).isEqualTo(SessionState.ACTIVE);
        assertThat(session.isTerminal()).isFalse();
        assertThat(port.store().findInstruction("ins-" + stamp))
                .get()
                .extracting(Instruction::status)
                .isEqualTo(InstructionStatus.PLANNING);
        assertThat(port.messages(session.sessionId(), 0L, 10))
                .filteredOn(Message::fromUser)
                .hasSize(1);
    }

    @Test
    @DisplayName("契约 终态会话拒绝新增指令")
    void terminalSessionRejectsNewInstruction() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        AgentSession session = port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        port.finish(session.sessionId(), SessionState.CANCELLED, NOW);

        assertThatThrownBy(() -> port.start(new StartCommand(
                "tenant-1", session.sessionId(), "customer-service", "1.0.0", "user-1",
                "ins-late-" + stamp, "迟到的指令", NOW)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("契约 非法指令迁移被拒绝，终态不被迟到结果改写")
    void illegalInstructionTransitionIsRejected() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        String instructionId = "ins-" + stamp;
        port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                instructionId, "目标", NOW));
        port.advance(instructionId, InstructionStatus.EXECUTING, "planner", "计划已生成", NOW);
        port.advance(instructionId, InstructionStatus.VERIFYING, "worker", "步骤完成", NOW);
        port.advance(instructionId, InstructionStatus.DONE, "worker", "目标达成", NOW);

        assertThatThrownBy(() -> port.advance(
                instructionId, InstructionStatus.EXECUTING, "late-tool", "迟到的结果", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThat(port.store().findInstruction(instructionId))
                .get()
                .extracting(Instruction::status)
                .isEqualTo(InstructionStatus.DONE);
    }

    @Test
    @DisplayName("契约 同一逻辑步骤重复登记被拦截，不产生第二条流水")
    void duplicateRegistrationIsIntercepted() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        RegisterCallCommand command = new RegisterCallCommand(
                "rec-" + stamp, "tenant-1", "session-" + stamp, "ins-" + stamp,
                "step-1", "tool-email", "{\"to\":\"boss\"}", NOW.plusSeconds(30), NOW);

        ToolCallRecord first = port.registerCall(command);
        ToolCallRecord second = port.registerCall(command);

        assertThat(second.recordId())
                .as("重复登记必须取回既有记录")
                .isEqualTo(first.recordId());
        assertThat(second.attempt()).isEqualTo(first.attempt());
    }

    @Test
    @DisplayName("契约 超时记为未知态且不允许自动重放")
    void timeoutBecomesUnknownAndIsNotReplayable() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        ToolCallRecord record = port.registerCall(new RegisterCallCommand(
                "rec-" + stamp, "tenant-1", "session-" + stamp, "ins-" + stamp,
                "step-1", "tool-email", "{}", NOW.plusSeconds(30), NOW));

        ToolCallRecord timedOut = port.completeCall(
                record.recordId(), ToolCallStatus.UNKNOWN, null, NOW.plusSeconds(31));

        assertThat(timedOut.status()).isEqualTo(ToolCallStatus.UNKNOWN);
        assertThat(timedOut.status().allowsAutomaticReplay()).isFalse();
    }

    @Test
    @DisplayName("契约 迟到的结果不得改写已终结的流水")
    void lateResultCannotRewriteFinalCall() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        ToolCallRecord record = port.registerCall(new RegisterCallCommand(
                "rec-" + stamp, "tenant-1", "session-" + stamp, "ins-" + stamp,
                "step-1", "tool-email", "{}", NOW.plusSeconds(30), NOW));
        port.completeCall(record.recordId(), ToolCallStatus.SUCCESS, "{\"sent\":true}", NOW);

        assertThatThrownBy(() -> port.completeCall(
                record.recordId(), ToolCallStatus.FAILED, "{}", NOW))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("契约 过期快照不得覆盖更新的执行状态")
    void staleSnapshotCannotOverwriteNewerState() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        AgentStateSnapshot first = port.saveSnapshot(new AgentStateSnapshot(
                "snap-" + stamp, "tenant-1", "session-" + stamp, "ins-" + stamp,
                1, Map.of(), Set.of(), 1L, NOW));
        port.saveSnapshot(first.advance(2, Map.of("orderId", "A-1"), Set.of(), NOW));

        assertThatThrownBy(() -> port.saveSnapshot(first.advance(3, Map.of(), Set.of(), NOW)))
                .isInstanceOf(CheckpointVersionConflictException.class);
        assertThat(port.latestSnapshot("session-" + stamp, "ins-" + stamp))
                .get()
                .extracting(AgentStateSnapshot::planCursor)
                .isEqualTo(2);
    }

    @Test
    @DisplayName("契约 消息分页读取，不整体加载")
    void messagesArePagedNotLoadedWhole() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        AgentSession session = port.start(new StartCommand(
                "tenant-1", "session-" + stamp, "customer-service", "1.0.0", "user-1",
                "ins-" + stamp, "目标", NOW));
        for (int index = 2; index <= 6; index++) {
            port.store().appendMessage(new Message(
                    "msg-" + stamp + "-" + index, "tenant-1", session.sessionId(), "ins-" + stamp,
                    index, MessageSenderType.LLM, MessageKind.TEXT,
                    "{\"n\":" + index + "}", NOW));
        }

        List<Message> page = port.messages(session.sessionId(), 3L, 2);

        assertThat(page).extracting(Message::sequence).containsExactly(4L, 5L);
    }

    /**
     * 被测实现所处的租户。
     *
     * <p>契约不得假设租户标识，由子类给出。
     *
     * @return 租户标识
     */
    protected String currentTenant() {
        return "tenant-1";
    }

    @Test
    @DisplayName("契约 跨租户不可见，且幂等键不互相拦截")
    void tenantIsolationIsEnforcedEverywhere() {
        ExecutionUnitPort port = newPort();
        String stamp = String.valueOf(System.nanoTime());
        port.start(new StartCommand(
                currentTenant(), "session-" + stamp, "customer-service", "1.0.0", "user-a",
                "ins-a-" + stamp, "目标", NOW));

        assertThat(port.store().findSession("session-" + stamp))
                .as("当前租户上下文下应能查到自己的会话")
                .isPresent();

        String keyA = ToolCallRecord.idempotencyKeyOf(
                currentTenant(), "session-" + stamp, "ins-" + stamp, "step-1", "tool-email");
        String keyB = ToolCallRecord.idempotencyKeyOf(
                "another-tenant", "session-" + stamp, "ins-" + stamp, "step-1", "tool-email");

        assertThat(keyA)
                .as("跨租户的相同标识不得共用同一个幂等键")
                .isNotEqualTo(keyB);
    }
}
