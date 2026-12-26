package io.github.itaudio.agentplatform.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 重试策略的规则守卫。
 *
 * <p>守的是「只有可确认失败才允许自动重放」这条不对称的规则：
 * 猜错的代价是重复副作用，因此默认必须是不重试。
 */
class RetryPolicyTest {

    @Test
    @DisplayName("只有失败允许自动重放")
    void onlyFailureAllowsAutomaticReplay() {
        assertThat(RetryPolicy.allowsAutomaticReplay(ToolCallStatus.FAILED)).isTrue();

        for (ToolCallStatus status : new ToolCallStatus[] {
                ToolCallStatus.TIMEOUT, ToolCallStatus.UNKNOWN, ToolCallStatus.SUCCESS,
                ToolCallStatus.CANCELLED, ToolCallStatus.RUNNING, ToolCallStatus.PENDING_APPROVAL}) {
            assertThat(RetryPolicy.allowsAutomaticReplay(status))
                    .as("状态 %s 不得允许自动重放", status)
                    .isFalse();
        }
    }

    @Test
    @DisplayName("空状态不允许重放")
    void nullStatusNeverReplays() {
        assertThat(RetryPolicy.allowsAutomaticReplay(null)).isFalse();
    }

    @Test
    @DisplayName("次数到上限即停止")
    void retriesStopAtTheLimit() {
        RetryPolicy policy = new RetryPolicy(3, Duration.ofMillis(100), Duration.ofSeconds(1));

        assertThat(policy.canRetry(0)).isTrue();
        assertThat(policy.canRetry(2)).isTrue();
        assertThat(policy.canRetry(3)).as("已达上限").isFalse();
        assertThat(policy.canRetry(4)).isFalse();
    }

    @Test
    @DisplayName("退避指数增长并封顶")
    void backoffGrowsExponentiallyAndIsCapped() {
        RetryPolicy policy = new RetryPolicy(10, Duration.ofMillis(100), Duration.ofMillis(350));

        assertThat(policy.backoffFor(1)).isEqualTo(Duration.ofMillis(100));
        assertThat(policy.backoffFor(2)).isEqualTo(Duration.ofMillis(200));
        assertThat(policy.backoffFor(3)).as("超过上限则封顶").isEqualTo(Duration.ofMillis(350));
        assertThat(policy.backoffFor(50)).as("极多次也不溢出").isEqualTo(Duration.ofMillis(350));
    }

    @Test
    @DisplayName("非法参数被拒绝")
    void invalidPolicyIsRejected() {
        assertThatThrownBy(() -> new RetryPolicy(0, Duration.ZERO, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("最多尝试次数");
        assertThatThrownBy(() -> new RetryPolicy(1, Duration.ofSeconds(2), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("退避上限");
        assertThatThrownBy(() -> new RetryPolicy(1, Duration.ZERO, Duration.ZERO).backoffFor(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("调用请求必填校验")
    void invocationRequiresIdentity() {
        assertThatThrownBy(() -> new ToolInvocation(" ", "tool", "{}", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("步骤");
        assertThatThrownBy(() -> new ToolInvocation("step", "", "{}", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工具");
        assertThatThrownBy(() -> new ToolInvocation("step", "tool", null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("入参");
    }
}
