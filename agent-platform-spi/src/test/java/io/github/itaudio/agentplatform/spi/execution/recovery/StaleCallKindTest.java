package io.github.itaudio.agentplatform.spi.execution.recovery;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 分流规则的守卫。
 *
 * <p>守的是保守优先：<b>未知永不被归为「可续」</b>。
 * 一旦归错，恢复就会把一个可能已生效的外部动作再发一次。
 */
class StaleCallKindTest {

    @Test
    @DisplayName("只有运行中可续")
    void onlyRunningIsResumable() {
        assertThat(StaleCallKind.of(ToolCallStatus.RUNNING)).isEqualTo(StaleCallKind.RESUMABLE);

        for (ToolCallStatus status : ToolCallStatus.values()) {
            if (status != ToolCallStatus.RUNNING) {
                assertThat(StaleCallKind.of(status))
                        .as("状态 %s 不得被归为可续", status)
                        .isNotEqualTo(StaleCallKind.RESUMABLE);
            }
        }
    }

    @Test
    @DisplayName("超时与未知一律需查证")
    void timeoutAndUnknownNeedProbe() {
        assertThat(StaleCallKind.of(ToolCallStatus.TIMEOUT)).isEqualTo(StaleCallKind.NEEDS_PROBE);
        assertThat(StaleCallKind.of(ToolCallStatus.UNKNOWN)).isEqualTo(StaleCallKind.NEEDS_PROBE);
    }

    @Test
    @DisplayName("待审批需人工")
    void pendingApprovalNeedsHuman() {
        assertThat(StaleCallKind.of(ToolCallStatus.PENDING_APPROVAL))
                .isEqualTo(StaleCallKind.NEEDS_HUMAN);
    }

    @Test
    @DisplayName("已有结论的调用被忽略")
    void concludedCallsAreIgnored() {
        for (ToolCallStatus status : new ToolCallStatus[] {
                ToolCallStatus.SUCCESS, ToolCallStatus.FAILED, ToolCallStatus.CANCELLED}) {
            assertThat(StaleCallKind.of(status))
                    .as("状态 %s 已有结论，恢复不得再动", status)
                    .isEqualTo(StaleCallKind.IGNORE);
        }
    }
}
