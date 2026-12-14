package io.github.itaudio.agentplatform.adapter.execution.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallScanner;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 恢复扫描的守卫。
 *
 * <p>守的是「未知态不会被漏掉」：
 * 只按超期筛选会漏掉「不超期但结果未知」的调用，
 * 而它们恰恰是最危险的一类 —— 可能已经产生了副作用。
 */
class StaleCallScannerTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("未超期但结果未知的调用仍被扫出")
    void unknownCallIsFoundEvenWhenNotOverdue() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        // 期限在未来：不是「超期」，但状态未知。
        store.createCall(call("rec-unknown", "step-1", ToolCallStatus.UNKNOWN,
                NOW.plusSeconds(3600)));
        StaleCallScanner scanner = new StaleCallScanner(store);

        StaleCallScanner.ScanResult result = scanner.scan(NOW, 50);

        assertThat(result.of(StaleCallKind.NEEDS_PROBE))
                .as("未知态必须在扫描结果里，否则永远没人查证它")
                .extracting(ToolCallRecord::recordId)
                .containsExactly("rec-unknown");
    }

    @Test
    @DisplayName("同一调用同时超期且未知时只出现一次")
    void sameCallIsNotDuplicated() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        store.createCall(call("rec-both", "step-1", ToolCallStatus.UNKNOWN,
                NOW.minusSeconds(3600)));
        StaleCallScanner scanner = new StaleCallScanner(store);

        StaleCallScanner.ScanResult result = scanner.scan(NOW, 50);

        assertThat(result.of(StaleCallKind.NEEDS_PROBE))
                .extracting(ToolCallRecord::recordId)
                .containsExactly("rec-both");
        assertThat(result.scanned()).isEqualTo(1);
    }

    @Test
    @DisplayName("运行中且超期的调用可续")
    void overdueRunningCallIsResumable() {
        InMemoryExecutionStore store = new InMemoryExecutionStore("tenant-1");
        store.createCall(call("rec-running", "step-1", ToolCallStatus.RUNNING,
                NOW.minusSeconds(3600)));
        StaleCallScanner scanner = new StaleCallScanner(store);

        StaleCallScanner.ScanResult result = scanner.scan(NOW, 50);

        assertThat(result.of(StaleCallKind.RESUMABLE))
                .extracting(ToolCallRecord::recordId)
                .containsExactly("rec-running");
    }

    /**
     * 构造一条调用。
     *
     * @param recordId 流水标识
     * @param stepId   步骤标识
     * @param status   状态
     * @param deadline 期限
     * @return 流水
     */
    private static ToolCallRecord call(
            String recordId, String stepId, ToolCallStatus status, Instant deadline) {
        return new ToolCallRecord(
                recordId, "tenant-1", "session-1", "ins-1", stepId, "tool-x", 1,
                "{}", null, status, deadline, 0L, NOW, NOW);
    }
}
