// d:\myproject\agent-platform\agent-platform-runtime\src\test\java\io\github\itaudio\agentplatform\runtime\recovery\RecoveryReplayHandlerTest.java
package io.github.itaudio.agentplatform.runtime.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 恢复重放测试：仅 RESUMABLE 幂等重放；NEEDS_PROBE 只审计；无执行器如实跳过。 */
class RecoveryReplayHandlerTest {

    /** 构造流水。 */
    private static ToolCallRecord record(String id, String step, ToolCallStatus status, Instant now) {
        return new ToolCallRecord(id, "tenant-a", "session-1", "instruction-1", step, "tool-a",
                1, "{}", null, status, now.minusSeconds(3600), 0L, now.minusSeconds(7200), now);
    }

    /** 组装一轮扫描。 */
    private static RecoveryScanScheduler.ScanRound round(Map<StaleCallKind, List<ToolCallRecord>> grouped) {
        return new RecoveryScanScheduler.ScanRound(Instant.now(), grouped, 3, false);
    }

    @Test
    @DisplayName("happy path：仅 RESUMABLE 被幂等重放，幂等键不含尝试次数")
    void onlyResumableReplayedIdempotently() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-a");
        Instant now = Instant.now();
        ToolCallRecord resumable = record("call-1", "s1", ToolCallStatus.RUNNING, now);
        ToolCallRecord probe = record("call-2", "s2", ToolCallStatus.UNKNOWN, now);
        ToolCallRecord human = record("call-3", "s3", ToolCallStatus.PENDING_APPROVAL, now);
        store.createCall(resumable);
        store.createCall(probe);
        store.createCall(human);
        Map<StaleCallKind, List<ToolCallRecord>> grouped = new EnumMap<>(StaleCallKind.class);
        grouped.put(StaleCallKind.RESUMABLE, List.of(resumable));
        grouped.put(StaleCallKind.NEEDS_PROBE, List.of(probe));
        grouped.put(StaleCallKind.NEEDS_HUMAN, List.of(human));
        AtomicInteger replayed = new AtomicInteger();
        RecoveryReplayHandler handler = new RecoveryReplayHandler(store, next -> {
            replayed.incrementAndGet();
            assertThat(next.attempt()).isEqualTo(2);
            assertThat(next.idempotencyKey()).isEqualTo(resumable.idempotencyKey());
        }, Clock.fixed(now, java.time.ZoneOffset.UTC));

        RecoveryReplayHandler.ReplayReport report = handler.handle(round(grouped));

        assertThat(report.replayed()).isEqualTo(1);
        assertThat(report.auditedOnly()).isEqualTo(2);
        assertThat(replayed.get()).isEqualTo(1);
        assertThat(store.findCall("call-1")).get()
                .satisfies(r -> assertThat(r.attempt()).isEqualTo(2));
        assertThat(store.findCall("call-2")).get()
                .satisfies(r -> assertThat(r.attempt()).isEqualTo(1));
    }

    @Test
    @DisplayName("failure path：无执行器时如实跳过，不假装重放成功")
    void withoutExecutorSkipsExplicitly() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-a");
        Instant now = Instant.now();
        ToolCallRecord resumable = record("call-1", "s1", ToolCallStatus.RUNNING, now);
        store.createCall(resumable);
        RecoveryReplayHandler handler = new RecoveryReplayHandler(
                store, null, Clock.fixed(now, java.time.ZoneOffset.UTC));
        Map<StaleCallKind, List<ToolCallRecord>> grouped =
                Map.of(StaleCallKind.RESUMABLE, List.of(resumable));

        RecoveryReplayHandler.ReplayReport report = handler.handle(round(grouped));

        assertThat(report.replayed()).isZero();
        assertThat(report.skipped()).isEqualTo(1);
        assertThat(store.findCall("call-1")).get()
                .satisfies(r -> assertThat(r.attempt()).isEqualTo(1));
    }
}
