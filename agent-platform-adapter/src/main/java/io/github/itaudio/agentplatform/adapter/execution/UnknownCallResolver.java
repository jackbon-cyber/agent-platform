package io.github.itaudio.agentplatform.adapter.execution;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallResolution;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import java.time.Clock;
import java.time.Instant;

/**
 * 结果未知调用的处置器。
 *
 * <p><b>唯一入口是查证，不是重放</b>：
 * 三态结论各自对应一个动作，且只有「确认未发生」才允许再试。
 *
 * <p><b>无法查证时转人工</b>：
 * 此时系统<b>没有</b>任何依据判断副作用是否发生，
 * 交给人工是唯一诚实的处置。
 */
public final class UnknownCallResolver {

    /** 存储。 */
    private final ExecutionStore store;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造处置器。
     *
     * @param store 存储；不可为 {@code null}
     * @param clock 时钟；不可为 {@code null}
     */
    public UnknownCallResolver(ExecutionStore store, Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("存储不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.store = store;
        this.clock = clock;
    }

    /**
     * 处置一条结果未知的调用。
     *
     * @param recordId 流水标识
     * @param probe    查证入口
     * @return 处置结论
     * @throws IllegalStateException 流水不存在、或状态不是未知时抛出
     */
    public ToolCallResolution resolve(String recordId, io.github.itaudio.agentplatform.spi.execution.ToolCallProbe probe) {
        if (probe == null) {
            throw new IllegalArgumentException("查证入口不能为空");
        }
        ToolCallRecord record = store.findCall(recordId)
                .orElseThrow(() -> new IllegalStateException("调用流水不存在: " + recordId));
        if (record.status() != ToolCallStatus.UNKNOWN && record.status() != ToolCallStatus.TIMEOUT) {
            // 只有未知才需要查证：成功不必查，失败可重试，取消不可复活。
            throw new IllegalStateException(
                    "只有结果未知的调用才需要查证，当前状态: " + record.status());
        }
        ToolCallResolution resolution = probe.probe(record);
        Instant now = Instant.now(clock);
        ToolCallStatus decided = switch (resolution) {
            case CONFIRMED_EXECUTED -> ToolCallStatus.SUCCESS;
            case CONFIRMED_NOT_EXECUTED -> ToolCallStatus.FAILED;
            case UNVERIFIABLE -> ToolCallStatus.PENDING_APPROVAL;
        };
        ToolCallRecord resolved = record.resolveUnknown(
                decided, "{\"resolution\":\"" + resolution.name() + "\"}", now);
        store.updateCall(resolved, record.revision());
        return resolution;
    }
}
