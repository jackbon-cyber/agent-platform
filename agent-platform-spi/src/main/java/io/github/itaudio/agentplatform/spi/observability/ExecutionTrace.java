package io.github.itaudio.agentplatform.spi.observability;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 执行追踪 —— 一次执行的全部跨度。
 *
 * <p><b>存在的意义是定位慢与错</b>：单看一条日志只能知道「发生了」，
 * 聚合成追踪才能回答「哪一步最慢、哪一步失败了」。
 *
 * @param traceId 追踪标识
 * @param spans   跨度集合（按开始时刻排序）
 */
public record ExecutionTrace(String traceId, List<ExecutionSpan> spans) {

    /**
     * 构造并校验追踪。
     */
    public ExecutionTrace {
        if (traceId == null || traceId.isBlank()) {
            throw new IllegalArgumentException("追踪标识不能为空");
        }
        if (spans == null) {
            throw new IllegalArgumentException("跨度集合不能为空（无步骤时请传空列表）");
        }
        List<ExecutionSpan> sorted = new ArrayList<>(spans);
        sorted.sort(Comparator.comparing(ExecutionSpan::startedAt));
        spans = List.copyOf(sorted);
    }

    /**
     * 总耗时（最早开始到最晚结束）。
     *
     * @return 总耗时；无跨度时为零
     */
    public Duration totalDuration() {
        if (spans.isEmpty()) {
            return Duration.ZERO;
        }
        var earliest = spans.stream().map(ExecutionSpan::startedAt)
                .min(Comparator.naturalOrder()).orElseThrow();
        var latest = spans.stream().map(ExecutionSpan::endedAt)
                .max(Comparator.naturalOrder()).orElseThrow();
        return Duration.between(earliest, latest);
    }

    /**
     * 最慢的一步。
     *
     * @return 最慢跨度；无跨度时为空
     */
    public Optional<ExecutionSpan> slowestSpan() {
        return spans.stream().max(Comparator.comparing(ExecutionSpan::duration));
    }

    /**
     * 失败的步骤。
     *
     * @return 非成功的跨度列表
     */
    public List<ExecutionSpan> failedSpans() {
        return spans.stream().filter(span -> !span.succeeded()).toList();
    }

    /**
     * 涉及的提示词版本。
     *
     * @return 版本标识集合（不含空值）
     */
    public Set<String> promptVersionIds() {
        Set<String> versions = new LinkedHashSet<>();
        for (ExecutionSpan span : spans) {
            if (span.promptVersionId() != null && !span.promptVersionId().isBlank()) {
                versions.add(span.promptVersionId());
            }
        }
        return Set.copyOf(versions);
    }

    /**
     * 是否有失败。
     *
     * @return 存在非成功跨度返回 {@code true}
     */
    public boolean hasFailure() {
        return spans.stream().anyMatch(span -> !span.succeeded());
    }
}
