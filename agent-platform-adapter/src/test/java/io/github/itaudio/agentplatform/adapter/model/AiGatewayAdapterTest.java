package io.github.itaudio.agentplatform.adapter.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.model.gateway.AiGatewayAdapter;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * AI 网关降级链的行为守护。
 *
 * <p><b>为什么降级链必须被真正跑一遍</b>：
 * 「上游不可用时按降级链自动切换」是最容易被写成「看起来对」的逻辑 ——
 * 只在 {@code available()} 返回 {@code false} 时切换的写法，
 * 遇到「可用但调用失败」的提供方就会把异常直接抛给调用方，
 * 降级链形同虚设。本测试同时覆盖<b>不可用</b>与<b>调用抛异常</b>两条切换路径。
 *
 * <p><b>为什么失败消息必须列出全部尝试过的提供方</b>：
 * 只报最后一个提供方，排障者会误判为「只有那一个有问题」，
 * 而实际上链上多个都不可用 —— 那些被跳过的提供方才是真正的修复线索。
 */
class AiGatewayAdapterTest {

    /** 契约请求使用的模型标识。 */
    private static final String MODEL_KEY = "gateway-model";

    @Test
    @DisplayName("网关 首选提供方不可用时按降级链顺序切换")
    void routesToTheNextProviderWhenThePreferredOneIsUnavailable() {
        UnavailableProvider unavailable = new UnavailableProvider("primary");
        WorkingProvider fallback = new WorkingProvider("secondary");
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(unavailable, fallback));

        ModelResponse response = gateway.route(request(), List.of("primary", "secondary"));

        assertThat(response.text()).isEqualTo(WorkingProvider.TEXT);
        assertThat(fallback.called())
                .as("首选不可用时必须切到链上下一个提供方")
                .isTrue();
    }

    @Test
    @DisplayName("网关 首选提供方调用抛异常时也切换 —— 不把异常直接抛给调用方")
    void routesToTheNextProviderWhenThePreferredOneThrows() {
        ThrowingProvider throwing = new ThrowingProvider("primary");
        WorkingProvider fallback = new WorkingProvider("secondary");
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(throwing, fallback));

        ModelResponse response = gateway.route(request(), List.of("primary", "secondary"));

        assertThat(response.text()).isEqualTo(WorkingProvider.TEXT);
        assertThat(fallback.called())
                .as("首选调用失败时必须切到链上下一个提供方")
                .isTrue();
    }

    @Test
    @DisplayName("网关 降级链顺序即优先级 —— 链上首个可用者胜出")
    void theFirstAvailableProviderInTheChainWins() {
        WorkingProvider primary = new WorkingProvider("primary");
        WorkingProvider secondary = new WorkingProvider("secondary");
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(primary, secondary));

        ModelResponse response = gateway.route(request(), List.of("primary", "secondary"));

        assertThat(response.text()).isEqualTo(WorkingProvider.TEXT);
        assertThat(primary.called())
                .as("链上首个可用者必须胜出")
                .isTrue();
        assertThat(secondary.called())
                .as("链上首个可用者胜出时，后续提供方不应被调用")
                .isFalse();
    }

    @Test
    @DisplayName("网关 全部提供方失败时异常消息列出每一个被尝试过的提供方")
    void failureMessageNamesEveryAttemptedProvider() {
        UnavailableProvider first = new UnavailableProvider("first");
        UnavailableProvider second = new UnavailableProvider("second");
        ThrowingProvider third = new ThrowingProvider("third");
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(first, second, third));

        assertThatThrownBy(() -> gateway.route(request(), List.of("first", "second", "third")))
                .isInstanceOf(AiGatewayPort.AiGatewayException.class)
                .as("失败消息必须指明全部被尝试过的提供方 —— 只报最后一个会让排障误判")
                .hasMessageContaining("first")
                .hasMessageContaining("second")
                .hasMessageContaining("third");
    }

    @Test
    @DisplayName("网关 切换事件被记录 —— 降级事实不得静默")
    void fallbackEventsAreRecorded() {
        UnavailableProvider unavailable = new UnavailableProvider("primary");
        WorkingProvider fallback = new WorkingProvider("secondary");
        List<AiGatewayAdapter.FallbackEvent> events = new ArrayList<>();
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(unavailable, fallback), events::add);

        gateway.route(request(), List.of("primary", "secondary"));

        assertThat(events)
                .as("切换事件必须被记录 —— 降级事实不得静默")
                .hasSize(1);
        AiGatewayAdapter.FallbackEvent event = events.get(0);
        assertThat(event.fromProviderId()).isEqualTo("primary");
        assertThat(event.toProviderId()).isEqualTo("secondary");
        assertThat(event.reason()).isNotBlank();
    }

    @Test
    @DisplayName("网关 空降级链直接失败 —— 不静默返回")
    void anEmptyFallbackChainFailsLoudly() {
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(new WorkingProvider("primary")));

        assertThatThrownBy(() -> gateway.route(request(), List.of()))
                .isInstanceOf(AiGatewayPort.AiGatewayException.class)
                .hasMessageContaining("降级链");
    }

    @Test
    @DisplayName("网关 链上标识未注册任何提供方时失败并指明该标识")
    void anUnregisteredProviderIdFailsLoudly() {
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(new WorkingProvider("primary")));

        assertThatThrownBy(() -> gateway.route(request(), List.of("missing")))
                .isInstanceOf(AiGatewayPort.AiGatewayException.class)
                .hasMessageContaining("missing");
    }

    @Test
    @DisplayName("网关 空入参被拒绝")
    void aNullRequestIsRejected() {
        AiGatewayPort gateway = new AiGatewayAdapter(List.of(new WorkingProvider("primary")));

        assertThatThrownBy(() -> gateway.route(null, List.of("primary")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("网关 重复的提供方标识被拒绝 —— 不静默覆盖")
    void duplicateProviderIdsAreRejectedLoudly() {
        List<ModelProviderPort> duplicated = List.of(
                new WorkingProvider("primary"), new WorkingProvider("primary"));

        assertThatThrownBy(() -> new AiGatewayAdapter(duplicated))
                .as("重复标识必须大声失败 —— 静默覆盖会让「配置里写了谁」与「实际跑了谁」对不上号")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("primary");
    }

    /**
     * 构造网关测试用的补全请求。
     *
     * @return 补全请求
     */
    private static ModelRequest request() {
        return ModelRequest.of(MODEL_KEY, "网关测试提示词");
    }

    /**
     * 可用的提供方 —— 恒可用、恒返回固定文本。
     */
    private static final class WorkingProvider implements ModelProviderPort {

        /** 提供方标识。 */
        private final String providerId;

        /** 是否被调用过。 */
        private boolean called;

        /**
         * 构造可用提供方。
         *
         * @param providerId 提供方标识
         */
        private WorkingProvider(String providerId) {
            this.providerId = providerId;
        }

        @Override
        public String id() {
            return providerId;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            called = true;
            return new ModelResponse(TEXT, 3, 5, "stop", Map.of());
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(
                    PROVIDER, providerId,
                    SUPPORTS_STREAMING, "false"));
        }

        /**
         * 是否被调用过。
         *
         * @return 被调用过返回 {@code true}
         */
        private boolean called() {
            return called;
        }

        /** 固定响应文本。 */
        private static final String TEXT = "网关可用提供方的响应";
    }

    /**
     * 不可用的提供方 —— {@code available()} 恒为 {@code false}。
     */
    private static final class UnavailableProvider implements ModelProviderPort {

        /** 提供方标识。 */
        private final String providerId;

        /**
         * 构造不可用提供方。
         *
         * @param providerId 提供方标识
         */
        private UnavailableProvider(String providerId) {
            this.providerId = providerId;
        }

        @Override
        public String id() {
            return providerId;
        }

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            throw new IllegalStateException("不可用的提供方不应被调用");
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(
                    PROVIDER, providerId,
                    SUPPORTS_STREAMING, "false"));
        }
    }

    /**
     * 调用即抛异常的提供方 —— 覆盖「可用但调用失败」的切换路径。
     */
    private static final class ThrowingProvider implements ModelProviderPort {

        /** 提供方标识。 */
        private final String providerId;

        /**
         * 构造抛异常的提供方。
         *
         * @param providerId 提供方标识
         */
        private ThrowingProvider(String providerId) {
            this.providerId = providerId;
        }

        @Override
        public String id() {
            return providerId;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public ModelResponse complete(ModelRequest request) {
            throw new ModelProviderPort.ModelProviderException(
                    "提供方 " + providerId + " 调用失败");
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(
                    PROVIDER, providerId,
                    SUPPORTS_STREAMING, "false"));
        }
    }
}
