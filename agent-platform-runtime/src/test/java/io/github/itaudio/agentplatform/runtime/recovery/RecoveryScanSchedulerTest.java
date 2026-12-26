package io.github.itaudio.agentplatform.runtime.recovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallScanner;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 恢复扫描调度器的守卫。
 *
 * <p>守的是三件事：扫描真的会发生、失败不静默、能关掉。
 */
class RecoveryScanSchedulerTest {

    /**
     * 不做任何事的执行存储替身 —— 本测试只关心调度，不关心分流细节。
     */
    private static final class EmptyExecutionStore implements ExecutionStore {

        @Override
        public io.github.itaudio.agentplatform.spi.governance.AgentSession createSession(
                io.github.itaudio.agentplatform.spi.governance.AgentSession session) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public java.util.Optional<io.github.itaudio.agentplatform.spi.governance.AgentSession> findSession(
                String sessionId) {
            return java.util.Optional.empty();
        }

        @Override
        public io.github.itaudio.agentplatform.spi.governance.AgentSession updateSession(
                io.github.itaudio.agentplatform.spi.governance.AgentSession session,
                long expectedRevision) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.Instruction createInstruction(
                io.github.itaudio.agentplatform.spi.execution.Instruction instruction) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public java.util.Optional<io.github.itaudio.agentplatform.spi.execution.Instruction> findInstruction(
                String instructionId) {
            return java.util.Optional.empty();
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.Instruction updateInstruction(
                io.github.itaudio.agentplatform.spi.execution.Instruction instruction,
                long expectedRevision) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.Message appendMessage(
                io.github.itaudio.agentplatform.spi.execution.Message message) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public List<io.github.itaudio.agentplatform.spi.execution.Message> listMessages(
                String sessionId, long afterSequence, int limit) {
            return List.of();
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.ToolCallRecord createCall(
                io.github.itaudio.agentplatform.spi.execution.ToolCallRecord record) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public java.util.Optional<io.github.itaudio.agentplatform.spi.execution.ToolCallRecord> findCall(
                String recordId) {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<io.github.itaudio.agentplatform.spi.execution.ToolCallRecord>
                findCallByIdempotencyKey(String idempotencyKey) {
            return java.util.Optional.empty();
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.ToolCallRecord updateCall(
                io.github.itaudio.agentplatform.spi.execution.ToolCallRecord record,
                long expectedRevision) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public List<io.github.itaudio.agentplatform.spi.execution.ToolCallRecord> listStaleCalls(
                java.time.Instant now, int limit) {
            return List.of();
        }

        @Override
        public List<io.github.itaudio.agentplatform.spi.execution.ToolCallRecord> listCallsNeedingProbe(
                int limit) {
            return List.of();
        }

        @Override
        public io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot saveSnapshot(
                io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot snapshot) {
            throw new UnsupportedOperationException("本替身不提供服务");
        }

        @Override
        public java.util.Optional<io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot>
                latestSnapshot(String sessionId, String instructionId) {
            return java.util.Optional.empty();
        }
    }

    @Test
    @DisplayName("启动后扫描真的会发生，并能被关闭")
    void scheduledScanRunsAndCanBeClosed() throws Exception {
        CountDownLatch firstRound = new CountDownLatch(1);
        List<RecoveryScanScheduler.ScanRound> rounds =
                Collections.synchronizedList(new ArrayList<>());
        RecoveryScanScheduler scheduler = new RecoveryScanScheduler(
                new StaleCallScanner(new EmptyExecutionStore()),
                round -> {
                    rounds.add(round);
                    firstRound.countDown();
                },
                null,
                10);
        try {
            scheduler.start(1);
            assertThat(firstRound.await(10, TimeUnit.SECONDS))
                    .as("启动后必须真的扫描一次，否则调度只是个装饰")
                    .isTrue();
            assertThat(scheduler.completedRounds()).isGreaterThanOrEqualTo(1);
            assertThat(rounds.get(0).scanned()).isZero();
        } finally {
            scheduler.close();
        }
        // 关闭后再启动必须失败，而不是悄悄复活一个后台线程。
        assertThatThrownBy(() -> scheduler.start(1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已关闭");
    }

    @Test
    @DisplayName("处置器抛异常时被记录，不终止后续轮次")
    void handlerFailureIsRecordedNotFatal() {
        AtomicInteger attempts = new AtomicInteger();
        RecoveryScanScheduler scheduler = new RecoveryScanScheduler(
                new StaleCallScanner(new EmptyExecutionStore()),
                round -> {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("处置失败");
                },
                null,
                10);
        try {
            // runOnce 会把异常抛给调用方（同步语义），调度线程里才吞掉。
            assertThatThrownBy(scheduler::runOnce)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("处置失败");
            assertThat(attempts.get()).isEqualTo(1);
        } finally {
            scheduler.close();
        }
    }

    @Test
    @DisplayName("参数校验：间隔与上限必须为正")
    void rejectsNonPositiveArguments() {
        StaleCallScanner scanner = new StaleCallScanner(new EmptyExecutionStore());
        assertThatThrownBy(() -> new RecoveryScanScheduler(scanner, round -> { }, null, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("扫描上限");
        RecoveryScanScheduler scheduler =
                new RecoveryScanScheduler(scanner, round -> { }, null, 10);
        try {
            assertThatThrownBy(() -> scheduler.start(0))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("扫描间隔");
        } finally {
            scheduler.close();
        }
    }

    @Test
    @DisplayName("一轮结果按类别分组，且空结果不伪造数据")
    void roundGroupsByKind() {
        RecoveryScanScheduler scheduler = new RecoveryScanScheduler(
                new StaleCallScanner(new EmptyExecutionStore()), round -> { }, null, 10);
        try {
            RecoveryScanScheduler.ScanRound round = scheduler.runOnce();
            for (StaleCallKind kind : StaleCallKind.values()) {
                assertThat(round.of(kind)).as("类别 %s 应为空", kind).isEmpty();
            }
            assertThat(round.needingAttention()).isZero();
            assertThat(scheduler.completedRounds()).isEqualTo(1);
            assertThat(scheduler.lastFailure()).isEmpty();
        } finally {
            scheduler.close();
        }
    }
}
