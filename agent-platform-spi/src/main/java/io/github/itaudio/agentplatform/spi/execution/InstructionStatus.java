package io.github.itaudio.agentplatform.spi.execution;

/**
 * 指令状态。
 *
 * <p><b>正常路径</b>：{@code PLANNING → EXECUTING → VERIFYING → DONE}。
 * <b>异常分支</b>：任一非终态可转 {@code FAILED} 或 {@code CANCELLED}。
 *
 * <p><b>为什么状态要显式建模而不是一个 boolean</b>：
 * 「执行完了」与「目标是达成了还是放弃了」是两件不同的事 ——
 * 只有 {@code DONE} 表示目标达成；{@code FAILED} 可按策略新建指令重试；
 * {@code CANCELLED} 表示调用方主动放弃，迟到的结果不得把它重新打开。
 */
public enum InstructionStatus {

    /** 规划中：正在生成或校验执行计划。 */
    PLANNING(0, false),

    /** 执行中：按计划游标推进步骤。 */
    EXECUTING(1, false),

    /** 校验中：计划步骤已完成，正在核对目标是否达成。 */
    VERIFYING(2, false),

    /** 已完成：目标达成。终态。 */
    DONE(3, true),

    /** 已失败：执行出错。终态，但可新建指令重试。 */
    FAILED(3, true),

    /** 已取消：调用方主动放弃。终态且不可复活。 */
    CANCELLED(3, true);

    /** 阶段序号，用于判定「是否为前进方向」。 */
    private final int phase;

    /** 是否终态。 */
    private final boolean terminal;

    InstructionStatus(int phase, boolean terminal) {
        this.phase = phase;
        this.terminal = terminal;
    }

    /**
     * 阶段序号。
     *
     * @return 阶段序号
     */
    public int phase() {
        return phase;
    }

    /**
     * 是否为终态。
     *
     * @return 终态返回 {@code true}
     */
    public boolean isTerminal() {
        return terminal;
    }
}
