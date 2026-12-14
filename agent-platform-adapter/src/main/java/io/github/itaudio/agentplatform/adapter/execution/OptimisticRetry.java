package io.github.itaudio.agentplatform.adapter.execution;

import java.time.Duration;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * 乐观锁重试 —— 冲突后<b>重新加载并重新判定</b>。
 *
 * <p><b>为什么不能原样重放</b>：
 * 版本冲突说明并发方已经改过这条数据。拿旧对象再写一次，
 * 等于把对方的修改覆盖掉 —— 而这正是乐观锁要防的事。
 * 所以冲突后必须重新读取最新状态，并在新状态上重新判定动作是否仍然合法。
 *
 * <p><b>为什么有上限</b>：
 * 高冲突场景下无界重试会拖住线程，且掩盖了真正的设计问题（热点写）。
 *
 * <p>本类不引入依赖：加载用 {@link Supplier}，判定用 {@link UnaryOperator}。
 */
public final class OptimisticRetry {

    /** 最大尝试次数。 */
    private final int maxAttempts;

    /** 退避上限。 */
    private final Duration maxBackoff;

    /**
     * 构造重试器。
     *
     * @param maxAttempts 最大尝试次数（含首次），必须为正
     * @param maxBackoff  退避上限
     */
    public OptimisticRetry(int maxAttempts, Duration maxBackoff) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("最大尝试次数必须为正: " + maxAttempts);
        }
        if (maxBackoff == null || maxBackoff.isNegative()) {
            throw new IllegalArgumentException("退避上限不能为负");
        }
        this.maxAttempts = maxAttempts;
        this.maxBackoff = maxBackoff;
    }

    /**
     * 执行一个可能冲突的写操作。
     *
     * @param loader  重新加载最新状态
     * @param action  在给定状态上执行动作并返回结果；参数为「最新状态」与「第几次尝试」
     * @param <T>     状态类型
     * @param <R>     结果类型
     * @return 动作结果
     * @throws IllegalStateException 达到上限仍冲突时抛出
     */
    public <T, R> R execute(Supplier<T> loader, BiFunction<T, Integer, R> action) {
        RuntimeException lastConflict = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            // 每一轮都重新加载：绝不拿上一轮的对象重放。
            T current = loader.get();
            try {
                return action.apply(current, attempt);
            } catch (io.github.itaudio.agentplatform.spi.execution.store.RevisionConflictException
                     | io.github.itaudio.agentplatform.spi.governance.store.SessionRevisionConflictException
                     conflict) {
                lastConflict = conflict;
                backoff(attempt);
            }
        }
        throw new IllegalStateException(
                "乐观锁冲突重试达到上限（" + maxAttempts + " 次），已放弃",
                lastConflict);
    }

    /**
     * 按指数退避等待（封顶）。
     *
     * <p>为了不让单元测试真的变慢，退避时长受 {@code maxBackoff} 约束，
     * 且不依赖系统时间计算。
     *
     * @param attempt 已尝试次数
     */
    private void backoff(int attempt) {
        long millis = Math.min(maxBackoff.toMillis(), 1L << Math.min(attempt, 10));
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("重试等待被中断", interrupted);
        }
    }
}
