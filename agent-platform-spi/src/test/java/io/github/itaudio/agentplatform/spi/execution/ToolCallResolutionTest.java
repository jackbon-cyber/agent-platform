package io.github.itaudio.agentplatform.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 查证结论的规则守卫。
 *
 * <p>守的是「只有确认未发生才允许再试」：
 * 无法查证时默认转人工，绝不因为「查不到」就当作「没发生」。
 */
class ToolCallResolutionTest {

    @Test
    @DisplayName("只有确认未发生才允许新尝试")
    void onlyConfirmedNotExecutedAllowsNewAttempt() {
        assertThat(ToolCallResolution.CONFIRMED_NOT_EXECUTED.allowsNewAttempt()).isTrue();
        assertThat(ToolCallResolution.CONFIRMED_EXECUTED.allowsNewAttempt()).isFalse();
        assertThat(ToolCallResolution.UNVERIFIABLE.allowsNewAttempt()).isFalse();
    }

    @Test
    @DisplayName("只有无法查证才转人工")
    void onlyUnverifiableRequiresHuman() {
        assertThat(ToolCallResolution.UNVERIFIABLE.requiresHumanDecision()).isTrue();
        assertThat(ToolCallResolution.CONFIRMED_EXECUTED.requiresHumanDecision()).isFalse();
        assertThat(ToolCallResolution.CONFIRMED_NOT_EXECUTED.requiresHumanDecision()).isFalse();
    }
}
