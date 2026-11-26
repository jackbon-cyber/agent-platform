package io.github.itaudio.agentplatform.spi.mcp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MCP 调用的按工具滑动窗口限流器 —— 平台侧限流策略的实现。
 *
 * <p><b>为什么限流策略在 spi 的参考实现里而不在 adapter</b>（R-T5-2 / R-T5-3）：
 * 限流是<b>平台治理语义</b>（按工具维度计数、超限即拒绝），
 * 不依赖任何技术栈 —— 滑动窗口计数用 JDK 的 {@link Instant} 与 {@link Map} 即可完成，
 * 没有需要委托给外部系统的部分。
 * 把它放 adapter 会让「平台策略」与「技术栈执行」反着来。
 *
 * <p><b>滑动窗口而非固定窗口</b>：固定窗口在窗口边界会让实际速率翻倍
 * （前一窗口末尾与后一窗口开头的突发可以叠加）。
 * 滑动窗口按「最近 {@code window} 内的调用次数」计数，更贴近真实速率。
 *
 * <p><b>按工具维度</b>：计数键是工具调用名 ——
 * 一个工具被限流时，同一智能体的其他工具不受影响（spec 明确要求）。
 *
 * <p><b>被拒绝的调用不占配额</b>：{@link #tryAcquire(String)} 在拒绝时
 * <b>不</b>写入调用时间戳 —— 否则连续被拒的请求会把窗口内的配额继续吃掉，
 * 使恢复时间远长于配置的窗口。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public final class SlidingWindowMcpRateLimiter implements McpRateLimiter {

    /** 不限流时的上限取值。 */
    public static final int UNLIMITED = Integer.MAX_VALUE;

    /** 限流上限；{@link #UNLIMITED} 表示不限流。 */
    private final int limit;

    /** 滑动窗口时长。 */
    private final Duration window;

    /** 时钟 —— 便于测试注入固定时钟。 */
    private final Clock clock;

    /** 工具调用名 → 该工具最近的调用时刻，按时间升序。 */
    private final Map<String, java.util.Deque<Instant>> calls = new ConcurrentHashMap<>();

    /**
     * 以默认窗口（1 分钟）创建限流器。
     *
     * @param limit 限流上限；非正数表示不限流
     */
    public SlidingWindowMcpRateLimiter(int limit) {
        this(limit, Duration.ofMinutes(1), Clock.systemUTC());
    }

    /**
     * 以指定窗口与时钟创建限流器。
     *
     * @param limit  限流上限；非正数表示不限流
     * @param window 滑动窗口时长；不可为 {@code null}，须为正数
     * @param clock  时钟；不可为 {@code null}
     * @throws IllegalArgumentException 窗口非正或时钟为 {@code null} 时抛出
     */
    public SlidingWindowMcpRateLimiter(int limit, Duration window, Clock clock) {
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("限流窗口时长必须为正数");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.limit = limit <= 0 ? UNLIMITED : limit;
        this.window = window;
        this.clock = clock;
    }

    @Override
    public boolean tryAcquire(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("限流键（工具调用名）不能为空");
        }
        if (limit == UNLIMITED) {
            return true;
        }
        Instant now = clock.instant();
        java.util.Deque<Instant> timestamps = calls.computeIfAbsent(
                qualifiedName, ignored -> new java.util.ArrayDeque<>());
        synchronized (timestamps) {
            evictExpired(timestamps, now);
            if (timestamps.size() >= limit) {
                // 超限 —— 不占用配额。
                return false;
            }
            timestamps.addLast(now);
            return true;
        }
    }

    @Override
    public int limit() {
        return limit;
    }

    /**
     * 返回当前滑动窗口时长。
     *
     * @return 窗口时长
     */
    public Duration window() {
        return window;
    }

    /**
     * 返回指定工具在当前窗口内的调用次数。
     *
     * @param qualifiedName 工具调用名
     * @return 当前窗口内的调用次数
     */
    public int currentCount(String qualifiedName) {
        java.util.Deque<Instant> timestamps = calls.get(qualifiedName);
        if (timestamps == null) {
            return 0;
        }
        synchronized (timestamps) {
            evictExpired(timestamps, clock.instant());
            return timestamps.size();
        }
    }

    /**
     * 清除全部计数。
     */
    public void reset() {
        calls.clear();
    }

    /**
     * 剔除窗口外的调用时刻。
     *
     * @param timestamps 调用时刻队列
     * @param now        当前时刻
     */
    private void evictExpired(java.util.Deque<Instant> timestamps, Instant now) {
        Instant boundary = now.minus(window);
        while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(boundary)) {
            timestamps.removeFirst();
        }
    }
}
