package io.github.itaudio.agentplatform.spi.observability;

import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.time.Duration;
import java.time.Instant;

/**
 * 执行跨度 —— 一个步骤的可观测事实。
 *
 * <p><b>不含提示词原文</b>：只带提示词<b>版本标识</b>。
 * 版本标识足以回答「是不是改版导致变差」，而原文属于隐私数据，
 * 由 {@link RedactionPolicy} 决定能否落盘。
 *
 * @param spanId       跨度标识
 * @param parentSpanId 父跨度；根跨度为 {@code null}
 * @param stepId       步骤标识
 * @param toolId       工具标识（非工具步骤时为 {@code null}）
 * @param promptVersionId 提示词版本标识（可为 {@code null}）
 * @param startedAt    开始时刻
 * @param endedAt      结束时刻
 * @param status       结束状态
 */
public record ExecutionSpan(
        String spanId,
        String parentSpanId,
        String stepId,
        String toolId,
        String promptVersionId,
        Instant startedAt,
        Instant endedAt,
        ToolCallStatus status) {

    /**
     * 构造并校验跨度。
     *
     * @throws IllegalArgumentException 必填缺失，或结束早于开始时抛出
     */
    public ExecutionSpan {
        if (spanId == null || spanId.isBlank()) {
            throw new IllegalArgumentException("跨度标识不能为空");
        }
        if (stepId == null || stepId.isBlank()) {
            throw new IllegalArgumentException("步骤标识不能为空");
        }
        if (startedAt == null || endedAt == null) {
            throw new IllegalArgumentException("开始与结束时刻不能为空");
        }
        if (endedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException(
                    "结束时刻不得早于开始时刻: " + startedAt + " -> " + endedAt);
        }
        if (status == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
    }

    /**
     * 耗时。
     *
     * @return 开始到结束的时长
     */
    public Duration duration() {
        return Duration.between(startedAt, endedAt);
    }

    /**
     * 是否为根跨度。
     *
     * @return 无父跨度返回 {@code true}
     */
    public boolean isRoot() {
        return parentSpanId == null;
    }

    /**
     * 是否成功。
     *
     * @return 状态为成功返回 {@code true}
     */
    public boolean succeeded() {
        return status == ToolCallStatus.SUCCESS;
    }
}
