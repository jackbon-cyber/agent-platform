package io.github.itaudio.agentplatform.spi.execution;

import java.time.Duration;

/**
 * 重试策略 —— 决定「这一次能不能自动重放」。
 *
 * <p><b>核心规则只有一条</b>：只有<b>可确认失败</b>才允许自动重放。
 * 超时与未知一律不允许，因为无法断言外部动作没有发生。
 *
 * <p><b>为什么是有界的</b>：无界重试会在外部系统持续故障时把线程与配额耗尽，
 * 而且它迟早会把一次「其实已经成功」的调用再发一遍。
 *
 * @param maxAttempts    最多尝试次数（含首次），必须为正
 * @param initialBackoff 首次退避
 * @param maxBackoff     退避上限
 */
public record RetryPolicy(int maxAttempts, Duration initialBackoff, Duration maxBackoff) {

    /** 默认策略：三次、指数退避、上限 30 秒。 */
    public static final RetryPolicy DEFAULT =
            new RetryPolicy(3, Duration.ofMillis(200), Duration.ofSeconds(30));

    /**
     * 构造并校验策略。
     *
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("最多尝试次数必须为正: " + maxAttempts);
        }
        if (initialBackoff == null || initialBackoff.isNegative()) {
            throw new IllegalArgumentException("首次退避不能为负");
        }
        if (maxBackoff == null || maxBackoff.isNegative()) {
            throw new IllegalArgumentException("退避上限不能为负");
        }
        if (initialBackoff.compareTo(maxBackoff) > 0) {
            throw new IllegalArgumentException("首次退避不能大于退避上限");
        }
    }

    /**
     * 给定状态是否允许自动重放。
     *
     * <p>只有 {@link ToolCallStatus#FAILED} 允许；其余（尤其
     * {@link ToolCallStatus#TIMEOUT} 与 {@link ToolCallStatus#UNKNOWN}）一律不允许。
     *
     * @param status 调用状态
     * @return 允许返回 {@code true}
     */
    public static boolean allowsAutomaticReplay(ToolCallStatus status) {
        return status != null && status.allowsAutomaticReplay();
    }

    /**
     * 给定已完成尝试次数后是否还能再试。
     *
     * @param attemptsSoFar 已完成尝试次数
     * @return 还能再试返回 {@code true}
     */
    public boolean canRetry(int attemptsSoFar) {
        return attemptsSoFar < maxAttempts;
    }

    /**
     * 第 n 次重试的退避时长（指数增长，封顶）。
     *
     * @param retryIndex 重试序号，从 1 开始
     * @return 退避时长
     * @throws IllegalArgumentException 序号非正时抛出
     */
    public Duration backoffFor(int retryIndex) {
        if (retryIndex < 1) {
            throw new IllegalArgumentException("重试序号必须从 1 开始: " + retryIndex);
        }
        Duration backoff = initialBackoff.multipliedBy(1L << Math.min(retryIndex - 1, 20));
        return backoff.compareTo(maxBackoff) > 0 ? maxBackoff : backoff;
    }
}
