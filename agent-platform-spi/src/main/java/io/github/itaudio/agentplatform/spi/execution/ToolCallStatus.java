package io.github.itaudio.agentplatform.spi.execution;

/**
 * 工具调用状态 —— 全项目<b>唯一</b>的定义处。
 *
 * <p><b>为什么必须只有一个定义处</b>：文档与实现里曾同时出现
 * {@code TIMEOUT}、{@code UNKNOWN}、{@code PENDING_APPROVAL} 的不同子集，
 * 同名字段在不同模块含义不同，排查时谁都不敢相信。
 *
 * <p><b>{@code TIMEOUT} 与 {@code UNKNOWN} 必须分开</b>：两者都不是失败。
 * {@code TIMEOUT} 表示「调用没在期限内返回」；{@code UNKNOWN} 表示
 * 「调用方不知道外部动作到底有没有发生」。后者是对外副作用场景的默认处置 ——
 * 邮件可能已经发出去了，直接当失败重放就是重复扣费的头号来源。
 */
public enum ToolCallStatus {

    /** 已登记、正在调用。 */
    RUNNING,

    /** 成功：外部动作已完成且结果已回写。 */
    SUCCESS,

    /** 失败：可确认外部动作未生效或已明确报错。 */
    FAILED,

    /** 超时：未在期限内返回。不等于失败，不得自动重放。 */
    TIMEOUT,

    /** 未知：调用方不知道结果。必须先查结果或转人工。 */
    UNKNOWN,

    /** 已取消：会话或指令被取消。迟到的结果只能追加审计事实。 */
    CANCELLED,

    /** 待人工审批：高危工具，等人批准后才可执行。 */
    PENDING_APPROVAL;

    /**
     * 是否为终结状态。
     *
     * @return 除 {@code RUNNING} 与 {@code PENDING_APPROVAL} 外均为终结状态
     */
    public boolean isFinal() {
        return this != RUNNING && this != PENDING_APPROVAL;
    }

    /**
     * 该状态下是否允许自动重放同一次调用。
     *
     * <p><b>只有 {@code FAILED} 允许</b>：其余非终结态或未知态都无法断言
     * 外部动作没有发生。
     *
     * @return 可安全重放返回 {@code true}
     */
    public boolean allowsAutomaticReplay() {
        return this == FAILED;
    }
}
