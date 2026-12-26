package io.github.itaudio.agentplatform.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * 指令状态机的规则守卫。
 *
 * <p>守的是「终态不可逆」与「只能前进或退出」两条硬规则 ——
 * 它们一旦失效，迟到的工具结果就能把已完成的任务改回执行中。
 */
class InstructionStateMachineTest {

    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("正向路径 规划 → 执行 → 校验 → 完成 全部合法")
    void happyPathIsAllowed() {
        assertThat(InstructionStateMachine.canTransition(
                InstructionStatus.PLANNING, InstructionStatus.EXECUTING)).isTrue();
        assertThat(InstructionStateMachine.canTransition(
                InstructionStatus.EXECUTING, InstructionStatus.VERIFYING)).isTrue();
        assertThat(InstructionStateMachine.canTransition(
                InstructionStatus.VERIFYING, InstructionStatus.DONE)).isTrue();
    }

    @Test
    @DisplayName("校验未达成可回到执行中，但不可重规划")
    void verifyingMayResumeExecutionButNotReplan() {
        assertThat(InstructionStateMachine.canTransition(
                InstructionStatus.VERIFYING, InstructionStatus.EXECUTING)).isTrue();
        assertThat(InstructionStateMachine.canTransition(
                InstructionStatus.VERIFYING, InstructionStatus.PLANNING)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = InstructionStatus.class,
            names = {"DONE", "FAILED", "CANCELLED"})
    @DisplayName("终态对任何目标都不可迁移")
    void terminalStatesCannotMoveAnywhere(InstructionStatus terminal) {
        for (InstructionStatus target : InstructionStatus.values()) {
            assertThat(InstructionStateMachine.canTransition(terminal, target))
                    .as("终态 %s 不得迁移到 %s", terminal, target)
                    .isFalse();
        }
    }

    @Test
    @DisplayName("非法迁移抛出异常而不是静默忽略")
    void illegalTransitionThrows() {
        assertThatThrownBy(() -> InstructionStateMachine.requireTransition(
                InstructionStatus.DONE, InstructionStatus.EXECUTING))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("非法的指令状态迁移");
    }

    @Test
    @DisplayName("进入终态必须给出原因，否则审计无法回答「为什么结束」")
    void terminalTransitionRequiresReason() {
        Instruction instruction = instructionAt(InstructionStatus.EXECUTING);
        assertThatThrownBy(() -> instruction.transition(
                InstructionStatus.CANCELLED, "user-1", " ", NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("原因");
    }

    @Test
    @DisplayName("合法迁移递增版本并写入迁移事实")
    void legalTransitionRecordsFactAndBumpsRevision() {
        Instruction instruction = instructionAt(InstructionStatus.PLANNING);

        Instruction moved = instruction.transition(
                InstructionStatus.EXECUTING, "planner", "计划已生成", NOW);

        assertThat(moved.status()).isEqualTo(InstructionStatus.EXECUTING);
        assertThat(moved.revision()).isEqualTo(instruction.revision() + 1);
        assertThat(moved.lastTransitionBy()).isEqualTo("planner");
        assertThat(moved.lastTransitionReason()).isEqualTo("计划已生成");
    }

    @Test
    @DisplayName("计划游标不可回退")
    void cursorCannotGoBackwards() {
        Instruction instruction = instructionAt(InstructionStatus.EXECUTING).advanceCursor(2, NOW);
        assertThatThrownBy(() -> instruction.advanceCursor(1, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不可回退");
    }

    /**
     * 构造一个处于指定状态的指令。
     *
     * @param status 状态
     * @return 指令
     */
    static Instruction instructionAt(InstructionStatus status) {
        String reason = status.isTerminal() ? "测试进入终态" : null;
        return new Instruction(
                "ins-1", "tenant-1", "session-1", "查询销售额并发送邮件", null,
                status, 0, 0, null, 0L, "tester", reason,
                NOW, NOW, null);
    }
}
