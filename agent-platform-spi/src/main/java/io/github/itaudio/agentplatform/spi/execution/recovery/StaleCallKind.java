package io.github.itaudio.agentplatform.spi.execution.recovery;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;

/**
 * 超期未完成调用的分流结果。
 *
 * <p><b>分流的唯一目的是决定「下一步谁来做」</b>，而不是立刻做什么：
 * 扫描若自己重放，就把安全判断藏进了后台线程。
 *
 * <p><b>顺序是保守优先的</b>：同一状态不得同时落入两个类别，
 * 且 {@link #RESUMABLE} 的准入条件最严 —— 宁可多问一次人，也不要多扣一次款。
 */
public enum StaleCallKind {

    /**
     * 可续：调用仍未完成且没有副作用证据，可在幂等边界内重新驱动。
     *
     * <p>只对 {@code RUNNING} 成立。
     */
    RESUMABLE,

    /**
     * 需查证：结果未知，必须先确认外部动作是否发生。
     *
     * <p>{@code TIMEOUT} 与 {@code UNKNOWN} 都归这里。
     */
    NEEDS_PROBE,

    /**
     * 需人工：已转人工审批或无法自动判定。
     *
     * <p>{@code PENDING_APPROVAL} 归这里。
     */
    NEEDS_HUMAN,

    /**
     * 忽略：已是终结状态，恢复不该再碰它。
     */
    IGNORE;

    /**
     * 按调用状态分流。
     *
     * @param status 调用状态
     * @return 分流结果
     */
    public static StaleCallKind of(io.github.itaudio.agentplatform.spi.execution.ToolCallStatus status) {        if (status == null) {
            throw new IllegalArgumentException("调用状态不能为空");
        }
        return switch (status) {
            case RUNNING -> RESUMABLE;
            // 超时与未知都无法断言外部动作是否发生：必须先查证。
            case TIMEOUT, UNKNOWN -> NEEDS_PROBE;
            case PENDING_APPROVAL -> NEEDS_HUMAN;
            // 成功、失败、取消都已有结论：恢复不得再动。
            case SUCCESS, FAILED, CANCELLED -> IGNORE;
        };
    }

    /**
     * 按调用流水分流。
     *
     * @param record 调用流水
     * @return 分流结果
     */
    public static StaleCallKind of(ToolCallRecord record) {
        if (record == null) {
            throw new IllegalArgumentException("调用流水不能为空");
        }
        return of(record.status());
    }

    /**
     * 是否需要在恢复时进一步处理。
     *
     * @return 非 {@link #IGNORE} 返回 {@code true}
     */
    public boolean needsAttention() {
        return this != IGNORE;
    }
}
