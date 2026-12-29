// d:\myproject\agent-platform\agent-platform-runtime\src\main\java\io\github\itaudio\agentplatform\runtime\recovery\RecoveryReplayHandler.java
package io.github.itaudio.agentplatform.runtime.recovery;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import java.time.Clock;
import java.util.List;

/**
 * 恢复扫描处置器 —— 只对 {@code RESUMABLE} 安全重放，其余只登记。
 *
 * <p><b>安全边界</b>：{@code RESUMABLE} 仅对应仍在运行且无副作用证据的调用，
 * 可在幂等边界内重新驱动；{@code NEEDS_PROBE}（结果未知，必须先查证外部世界）
 * 与 {@code NEEDS_HUMAN}（等审批）绝不自动重放——
 * 把「可能重复扣费」的决定藏进后台循环，是最危险的做法。
 *
 * <p><b>幂等键跨重试稳定</b>：重放走 {@link ToolCallRecord#nextAttempt}，
 * 幂等键组成不变（不含尝试次数），重复处置命中同一条记录，被唯一约束拦住。
 *
 * <p><b>无执行器如实跳过</b>：未注入 {@link ReplayExecutor} 时只推进尝试账并计数跳过，
 * 不假装已经重放成功。
 */
public final class RecoveryReplayHandler {

    /** 重放执行器 —— 真正再次驱动外部调用的端口；可为空表示仅登记不重放。 */
    @FunctionalInterface
    public interface ReplayExecutor {

        /**
         * 重放一次调用。
         *
         * @param nextAttempt 已推进尝试次数的新流水（幂等键与原流水相同）
         */
        void replay(ToolCallRecord nextAttempt);
    }

    /** 执行事实存储。 */
    private final ExecutionStore store;

    /** 重放执行器；可为空。 */
    private final ReplayExecutor executor;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造处置器。
     *
     * @param store    执行事实存储
     * @param executor 重放执行器；可为 {@code null}（仅登记）
     * @param clock    时钟；为 {@code null} 时使用 UTC 系统时钟
     * @throws IllegalArgumentException 存储为空时抛出
     */
    public RecoveryReplayHandler(ExecutionStore store, ReplayExecutor executor, Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("执行事实存储不能为空");
        }
        this.store = store;
        this.executor = executor;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 处置一轮扫描结果。
     *
     * @param round 一轮扫描结果
     * @return 处置报告（重放数、跳过数、仅登记数）
     */
    public ReplayReport handle(RecoveryScanScheduler.ScanRound round) {
        if (round == null) {
            throw new IllegalArgumentException("扫描轮次不能为空");
        }
        int replayed = 0;
        int skipped = 0;
        List<ToolCallRecord> resumable = round.of(StaleCallKind.RESUMABLE);
        for (ToolCallRecord record : resumable) {
            if (executor == null) {
                skipped++;
                continue;
            }
            ToolCallRecord nextAttempt = record.nextAttempt(clock.instant());
            store.updateCall(nextAttempt, record.revision());
            executor.replay(nextAttempt);
            replayed++;
        }
        int auditedOnly = round.of(StaleCallKind.NEEDS_PROBE).size()
                + round.of(StaleCallKind.NEEDS_HUMAN).size();
        return new ReplayReport(replayed, skipped, auditedOnly);
    }

    /**
     * 一轮处置的统计。
     *
     * @param replayed    已重放数（仅 {@code RESUMABLE} 且已注入执行器）
     * @param skipped     因无执行器而跳过数
     * @param auditedOnly 仅登记（查证 + 人工）数，绝不自动重放
     */
    public record ReplayReport(int replayed, int skipped, int auditedOnly) {
    }
}
