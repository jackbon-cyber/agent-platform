package io.github.itaudio.agentplatform.adapter.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 固定响应模型提供方（降级实现）的行为守护。
 *
 * <p><b>为什么降级实现也要有独立守护</b>：
 * 契约测试保证「它满足契约」，但契约不保证
 * 「它确实是降级实现且没有谎报能力」——
 * 一份谎称自己是生产实现的降级实现，
 * 会让装配期误以为「无需降级」，降级因此静默发生。
 */
class FixedResponseModelProviderTest {

    @Test
    @DisplayName("降级 补全返回固定响应，标记为降级且不虚报 token 用量")
    void completionReturnsTheFixedDegradedResponse() {
        FixedResponseModelProvider provider = new FixedResponseModelProvider();

        ModelResponse response = provider.complete(ModelRequest.of("any-model", "任意提示词"));

        assertThat(response.text())
                .as("降级实现必须返回确定的响应 —— 抛异常的话降级就只是换了个错误来源")
                .isEqualTo(FixedResponseModelProvider.DEFAULT_RESPONSE_TEXT);
        assertThat(response.finishReason())
                .as("降级响应必须以专门的结束原因标记 —— 否则会被误认为正常输出")
                .isEqualTo(FixedResponseModelProvider.DEFAULT_FINISH_REASON);
        assertThat(response.inputTokens())
                .as("降级响应没有经过真实推理 —— 不得虚报 token 用量")
                .isZero();
        assertThat(response.outputTokens()).isZero();
        assertThat(response.metadata("degraded"))
                .as("降级事实必须写进元数据 —— 不得静默")
                .contains("true");
    }

    @Test
    @DisplayName("降级 提供方恒为可用 —— 否则降级链会断")
    void theDegradationProviderIsAlwaysAvailable() {
        FixedResponseModelProvider provider = new FixedResponseModelProvider();

        assertThat(provider.available())
                .as("降级实现必须永远可用 —— 它存在的意义就是兜底")
                .isTrue();
    }

    @Test
    @DisplayName("降级 能力声明包含提供方标识，且不谎称支持流式")
    void capabilityDeclaresProviderWithoutClaimingStreaming() {
        FixedResponseModelProvider provider = new FixedResponseModelProvider();

        assertThat(provider.capability().attribute(ModelProviderPort.PROVIDER))
                .contains(FixedResponseModelProvider.IMPLEMENTATION_ID);
        assertThat(provider.capability().attribute(ModelProviderPort.SUPPORTS_STREAMING))
                .contains("false");
    }

    @Test
    @DisplayName("降级 补全空请求被拒绝")
    void aNullRequestIsRejected() {
        FixedResponseModelProvider provider = new FixedResponseModelProvider();

        assertThatThrownBy(() -> provider.complete(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("降级 空响应文本在构造时被拒绝")
    void aBlankResponseTextIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new FixedResponseModelProvider("  "))
                .as("空响应文本会让降级响应对调用方毫无意义")
                .isInstanceOf(IllegalArgumentException.class);
    }
}
