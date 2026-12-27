package io.github.itaudio.agentplatform.spi.guardrails;

/**
 * 审批状态。
 *
 * <p><b>过期不是独立状态</b>：它由当前时刻与期限计算得出（见
 * {@link ApprovalRequest#isExpired(java.time.Instant)}）。
 * 若把过期做成状态字段，就必须有后台任务去改写它，而那个任务一旦没跑，
 * 一条早已失效的批准就会被当成有效。
 */
public enum ApprovalStatus {

    /** 等待人工决定。 */
    PENDING,

    /** 已批准（仍可能已过期）。 */
    APPROVED,

    /** 已拒绝。 */
    REJECTED,

    /** 超时未决：Fail-Closed 默认拒绝，由系统记录以区别于人工拒绝。 */
    EXPIRED;

    /**
     * 是否已有决定。
     *
     * @return 非待审批返回 {@code true}
     */
    public boolean isDecided() {
        return this != PENDING;
    }
}
