package io.github.itaudio.agentplatform.spi.observability;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 执行度量 —— 状态计数与耗时分布。
 *
 * <p><b>未知与超时独立计数</b>，绝不并入失败：
 * 它们的处置完全不同（查证 vs 重试）。
 * 看板上把三者混成一个「错误率」，会让运维对未知态做错误的重试，
 * 而那正是重复副作用的来源。
 *
 * @param succeeded        成功数
 * @param failed           可确认失败数
 * @param unknown          结果未知数
 * @param timedOut         超时数
 * @param retried          重试次数
 * @param outboxBacklog    发件箱积压（待发送事件数）
 * @param durations        耗时样本
 */
public record ExecutionMetrics(
        long succeeded,
        long failed,
        long unknown,
        long timedOut,
        long retried,
        long outboxBacklog,
        List<Duration> durations) {

    /**
     * 构造并校验度量。
     */
    public ExecutionMetrics {
        if (succeeded < 0 || failed < 0 || unknown < 0 || timedOut < 0
                || retried < 0 || outboxBacklog < 0) {
            throw new IllegalArgumentException("计数不能为负");
        }
        durations = durations == null ? List.of() : List.copyOf(durations);
    }

    /**
     * 空度量。
     *
     * @return 全零度量
     */
    public static ExecutionMetrics empty() {
        return new ExecutionMetrics(0, 0, 0, 0, 0, 0, List.of());
    }

    /**
     * 有结论的调用总数（不含未知与超时）。
     *
     * @return 成功 + 失败
     */
    public long concluded() {
        return succeeded + failed;
    }

    /**
     * 需要有人过问的调用数（未知 + 超时）。
     *
     * @return 待查证数
     */
    public long needsAttention() {
        return unknown + timedOut;
    }

    /**
     * 成功率（只按有结论的调用计算）。
     *
     * <p>无结论样本时返回 {@link Double#NaN} 而不是 0 或 1：
     * 「没有数据」与「全都失败」必须能区分。
     *
     * @return 成功率；无样本时为 {@code NaN}
     */
    public double successRate() {
        long concluded = concluded();
        return concluded == 0 ? Double.NaN : (double) succeeded / concluded;
    }

    /**
     * 耗时分位（最近秩法）。
     *
     * @param percentile 分位，取值 (0, 1]
     * @return 分位耗时；无样本时为空
     * @throws IllegalArgumentException 分位越界时抛出
     */
    public java.util.Optional<Duration> durationPercentile(double percentile) {
        if (!(percentile > 0.0 && percentile <= 1.0)) {
            throw new IllegalArgumentException("分位必须在 (0, 1] 之间: " + percentile);
        }
        if (durations.isEmpty()) {
            // 无样本：明确返回空，而不是除零或造一个假值。
            return java.util.Optional.empty();
        }
        List<Duration> sorted = new ArrayList<>(durations);
        sorted.sort(java.util.Comparator.naturalOrder());
        int rank = (int) Math.ceil(percentile * sorted.size());
        int index = Math.min(Math.max(rank - 1, 0), sorted.size() - 1);
        return java.util.Optional.of(sorted.get(index));
    }

    /**
     * 中位耗时。
     *
     * @return 中位数；无样本时为空
     */
    public java.util.Optional<Duration> medianDuration() {
        return durationPercentile(0.5);
    }

    /**
     * 高分位耗时（p95）。
     *
     * @return p95；无样本时为空
     */
    public java.util.Optional<Duration> p95Duration() {
        return durationPercentile(0.95);
    }
}
