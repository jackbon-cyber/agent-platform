package io.github.itaudio.agentplatform.spi.governance;

/**
 * 会话状态。
 *
 * <p>状态机是<b>单向</b>的：{@code ACTIVE} 是<b>唯一</b>的非终态，
 * 可转为任一终态；终态之间不可互转，也不可回到 {@code ACTIVE}。
 *
 * <p><b>为什么把终态分开而不是只留一个 {@code TERMINATED}</b>：
 * 「正常完成」「失败」「用户取消」在恢复与审计时处置完全不同 ——
 * 完成的任务不该被恢复守护重新拉起，取消的任务不能被迟到的结果复活，
 * 失败的才可能重试。合并成一个终态，这些判断就只能靠猜。
 *
 * <p>{@code TERMINATED} 保留为历史值：它表示「被显式终止且原因未细分」，
 * 与新增的三个终态同属终态族，语义上不冲突。
 */
public enum SessionState {

    /** 活跃：可接受输入，可续用。唯一的非终态。 */
    ACTIVE,

    /** 已终止：拒绝新输入，状态不再变化（原因未细分的历史值）。 */
    TERMINATED,

    /** 已完成：任务目标达成，不可恢复、不可续用。 */
    COMPLETED,

    /** 已失败：执行出错，可按策略新建指令重试，但本会话不可复活。 */
    FAILED,

    /** 已取消：调用方主动放弃，迟到的结果不得重新打开它。 */
    CANCELLED;

    /**
     * 是否为终态。
     *
     * @return 终态返回 {@code true}；{@code ACTIVE} 返回 {@code false}
     */
    public boolean isTerminal() {
        return this != ACTIVE;
    }
}
