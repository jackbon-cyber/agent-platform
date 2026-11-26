package io.github.itaudio.agentplatform.core.memory.episodic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 衰减策略的行为守护（R-T5-3）。
 *
 * <p><b>公式</b>：{@code w(t) = w₀ · 0.5 ^ (elapsed / halfLife)}
 */
class DecayPolicyTest {

    /** 基准时刻。 */
    private static final Instant BASE = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    @DisplayName("5.3 半衰期时刻权重恰好减半")
    void weightHalvesAtOneHalfLife() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        double weight = policy.weightAt(BASE, BASE.plus(Duration.ofHours(24)));

        assertThat(weight).isCloseTo(0.5d, within(1.0e-9));
    }

    @Test
    @DisplayName("5.3 两个半衰期权重为四分之一")
    void weightIsOneQuarterAtTwoHalfLives() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        double weight = policy.weightAt(BASE, BASE.plus(Duration.ofHours(48)));

        assertThat(weight).isCloseTo(0.25d, within(1.0e-9));
    }

    @Test
    @DisplayName("5.3 零时长权重为 1 —— 刚发生的情景不衰减")
    void weightIsOneAtZeroElapsed() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        assertThat(policy.weightAt(BASE, BASE)).isCloseTo(1.0d, within(1.0e-9));
    }

    @Test
    @DisplayName("5.3 权重随时间单调不增")
    void weightIsMonotonicallyNonIncreasing() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        double previous = policy.weightAt(BASE, BASE);
        for (int hour = 1; hour <= 72; hour++) {
            double current = policy.weightAt(BASE, BASE.plus(Duration.ofHours(hour)));
            assertThat(current).isLessThanOrEqualTo(previous);
            previous = current;
        }
    }

    @Test
    @DisplayName("5.3 低于阈值的记忆被判为陈旧")
    void staleWhenBelowThreshold() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.25d);

        assertThat(policy.isStale(BASE, BASE.plus(Duration.ofHours(24))))
                .as("半衰期后权重 0.5 仍高于阈值 0.25")
                .isFalse();
        assertThat(policy.isStale(BASE, BASE.plus(Duration.ofHours(48))))
                .as("两个半衰期后权重 0.25，不低于阈值")
                .isFalse();
        assertThat(policy.isStale(BASE, BASE.plus(Duration.ofHours(72))))
                .as("三个半衰期后权重 0.125，低于阈值 0.25")
                .isTrue();
    }

    @Test
    @DisplayName("5.3 未来时刻的情景不衰减 —— 负 elapsed 不得让权重大于 1")
    void futureEpisodeDoesNotGainWeight() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        double weight = policy.weightAt(BASE, BASE.minus(Duration.ofHours(24)));

        assertThat(weight)
                .as("挂钟漂移不得让权重超过 1")
                .isLessThanOrEqualTo(1.0d);
    }

    @Test
    @DisplayName("5.3 非法参数立即拒绝")
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new DecayPolicy(Duration.ZERO, 0.1d))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecayPolicy(Duration.ofHours(-1), 0.1d))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecayPolicy(Duration.ofHours(1), 1.5d))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecayPolicy(Duration.ofHours(1), -0.1d))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.3 参数为 null 时拒绝，而不是抛 NPE")
    void rejectsNullArguments() {
        DecayPolicy policy = new DecayPolicy(Duration.ofHours(24), 0.1d);

        assertThatThrownBy(() -> policy.weightAt(null, BASE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.weightAt(BASE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
