package io.github.itaudio.agentplatform.spi.execution.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 恢复报告的守卫。
 *
 * <p>守的是「不许把部分完成说成成功」。
 */
class RecoveryReportTest {

    @Test
    @DisplayName("有放弃项时不得声称完全恢复")
    void partialRecoveryIsNotFull() {
        RecoveryReport report = new RecoveryReport(
                "session-1", "ins-1",
                List.of("step-1"),
                List.of(new RecoveryReport.AbandonedItem("rec-9", "结果未知，需查证")),
                "检查点 v3 与调用流水取并集");

        assertThat(report.fullyRecovered()).isFalse();
        assertThat(report.abandonedItems()).hasSize(1);
    }

    @Test
    @DisplayName("无放弃项时才算完全恢复")
    void fullRecoveryWhenNothingAbandoned() {
        RecoveryReport report = new RecoveryReport(
                "session-1", "ins-1", List.of("step-1", "step-2"), List.of(), "无检查点");

        assertThat(report.fullyRecovered()).isTrue();
    }

    @Test
    @DisplayName("放弃项必须说明原因")
    void abandonedItemRequiresReason() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> new RecoveryReport.AbandonedItem("rec-1", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("原因");
    }
}
