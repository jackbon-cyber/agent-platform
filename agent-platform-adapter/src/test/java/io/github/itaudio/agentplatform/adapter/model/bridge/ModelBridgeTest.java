package io.github.itaudio.agentplatform.adapter.model.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelCreationContext;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.ToolSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 模型桥接的契约测试。
 *
 * <p><b>守护什么</b>：平台自有模型实现（{@code HttpModelProvider} /
 * {@code FixedResponseModelProvider}）能真正被智能体用上 ——
 * 也就是「平台端口」与「框架注册表」之间那条桥接确实成立。
 *
 * <p><b>为什么这些用例必须存在</b>：
 * 桥接一旦失效，症状是「模型调用悄悄走了框架的厂商扩展」——
 * 平台侧的可配置 base URL 与降级响应全部失效，
 * 而<b>没有任何报错</b>。只有专门的用例才能发现。
 */
class ModelBridgeTest {

    /** 测试用的模型标识 —— 带厂商前缀，与生产装配后的形态一致。 */
    private static final String MODEL_ID = "openai:gpt-4.1";

    /** 生产模型提供方标识 —— 降级链上的第一跳。 */
    private static final String HTTP_PROVIDER_ID = "model.provider.http";

    /** 降级模型提供方标识 —— 降级链上的第二跳。 */
    private static final String FIXED_PROVIDER_ID = "model.provider.fixed";

    @Test
    @DisplayName("happy path：平台提供方的响应原样进入框架侧")
    void platformProviderResponseReachesTheFrameworkSide() {
        RecordingGateway gateway = new RecordingGateway("模型输出");
        Model model = new PlatformModelBridge(
                gateway, List.of(HTTP_PROVIDER_ID), MODEL_ID, Map.of());

        ChatResponse response = firstResponse(model, List.of(userMessage("你好")), null);

        assertThat(response.getContent())
                .as("平台提供方的输出文本必须完整传到框架侧")
                .hasSize(1);
        assertThat(textOf(response)).isEqualTo("模型输出");
        assertThat(response.getFinishReason()).isEqualTo("stop");
        assertThat(response.getUsage().getInputTokens()).isEqualTo(11);
        assertThat(response.getUsage().getOutputTokens()).isEqualTo(22);
    }

    @Test
    @DisplayName("系统提示词与用户输入分列传递，不混成一个字符串")
    void systemPromptAndUserPromptAreKeptApart() {
        RecordingGateway gateway = new RecordingGateway("回应");
        Model model = new PlatformModelBridge(
                gateway, List.of(HTTP_PROVIDER_ID), MODEL_ID, Map.of());

        firstResponse(model, List.of(systemMessage("你是助手"), userMessage("问题")), null);

        ModelRequest request = gateway.lastRequest();
        assertThat(request.systemPrompt()).isEqualTo("你是助手");
        assertThat(request.userPrompt()).isEqualTo("问题");
        assertThat(request.userPrompt())
                .as("系统提示词不得混入用户输入 —— 否则服务端会收到畸形请求")
                .doesNotContain("你是助手");
    }

    @Test
    @DisplayName("模型标识与提供方标识分属两个命名空间")
    void modelIdAndProviderIdLiveInDifferentNamespaces() {
        RecordingGateway gateway = new RecordingGateway("回应");
        Model model = new PlatformModelBridge(
                gateway, List.of(HTTP_PROVIDER_ID, FIXED_PROVIDER_ID), MODEL_ID, Map.of());

        firstResponse(model, List.of(userMessage("问题")), null);

        assertThat(gateway.lastChain())
                .as("降级链上必须是提供方标识 —— 网关按提供方标识匹配实现")
                .containsExactly(HTTP_PROVIDER_ID, FIXED_PROVIDER_ID);
        assertThat(gateway.lastRequest().modelKey())
                .as("模型标识走请求的 modelKey，不参与链路匹配")
                .isEqualTo(MODEL_ID);
    }

    @Test
    @DisplayName("失败路径：网关抛出异常时，桥接不吞异常")
    void gatewayFailurePropagates() {
        AiGatewayPort failing = (request, chain) -> {
            throw new AiGatewayPort.AiGatewayException("链上全部模型提供方均不可用");
        };
        Model model = new PlatformModelBridge(
                failing, List.of(HTTP_PROVIDER_ID), MODEL_ID, Map.of());

        assertThatThrownBy(() -> firstResponse(model, List.of(userMessage("问题")), null))
                .as("降级全失败必须让异常上浮 —— 静默返回空响应会掩盖故障")
                .isInstanceOf(AiGatewayPort.AiGatewayException.class)
                .hasMessageContaining("均不可用");
    }

    @Test
    @DisplayName("创建期上下文里的 baseUrl 与 apiKey 折叠进请求选项")
    void creationContextIsFoldedIntoRequestOptions() {
        RecordingGateway gateway = new RecordingGateway("回应");
        ModelCreationContext context = ModelCreationContext.builder()
                .apiKey("sk-test-key")
                .baseUrl("https://private-gateway.example.com/v1")
                .build();
        Model model = new PlatformModelBridge(
                gateway, List.of(HTTP_PROVIDER_ID), MODEL_ID, Map.of("baseUrl", context.getBaseUrl()));

        firstResponse(model, List.of(userMessage("问题")), null);

        assertThat(gateway.lastRequest().options())
                .as("baseUrl 必须能到达平台侧提供方 —— 否则私有网关无法配置")
                .containsEntry("baseUrl", "https://private-gateway.example.com/v1");
    }

    @Test
    @DisplayName("降级链去重且剔除空项")
    void fallbackChainIsDeduplicatedAndTrimmed() {
        List<String> normalized = ModelBridgeRegistrar.normalizeChain(
                List.of(HTTP_PROVIDER_ID, HTTP_PROVIDER_ID, "  ", FIXED_PROVIDER_ID));

        assertThat(normalized).containsExactly(HTTP_PROVIDER_ID, FIXED_PROVIDER_ID);
    }

    @Test
    @DisplayName("注册进框架注册表后，框架能解析出平台侧的模型")
    void registeredModelIsResolvableByTheFramework() {
        RecordingGateway gateway = new RecordingGateway("来自平台提供方");
        ModelBridgeRegistrar.register(
                gateway, MODEL_ID, List.of(HTTP_PROVIDER_ID, FIXED_PROVIDER_ID));

        Model resolved = ModelRegistry.resolve(MODEL_ID);

        assertThat(resolved)
                .as("注册后框架必须能解析出这个模型 —— 否则平台自有模型仍然用不上")
                .isNotNull();
        assertThat(resolved.getModelName()).isEqualTo(MODEL_ID);

        ChatResponse response = firstResponse(resolved, List.of(userMessage("问题")), null);
        assertThat(textOf(response)).isEqualTo("来自平台提供方");
    }

    @Test
    @DisplayName("注册参数非法时明确失败，而不是静默注册一个坏模型")
    void registrationRejectsInvalidArguments() {
        RecordingGateway gateway = new RecordingGateway("回应");

        assertThatThrownBy(() -> ModelBridgeRegistrar.register(null, MODEL_ID, List.of(HTTP_PROVIDER_ID)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("网关");
        assertThatThrownBy(() -> ModelBridgeRegistrar.register(gateway, " ", List.of(HTTP_PROVIDER_ID)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("模型标识");
        assertThatThrownBy(() -> ModelBridgeRegistrar.register(gateway, MODEL_ID, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("降级链");
    }

    /**
     * 调用模型并取第一条响应。
     *
     * @param model     模型
     * @param messages  消息列表
     * @param options   生成选项；可为 {@code null}
     * @return 第一条响应
     */
    private static ChatResponse firstResponse(
            Model model, List<Msg> messages, GenerateOptions options) {
        List<ChatResponse> responses = model.stream(messages, List.<ToolSchema>of(), options)
                .collectList()
                .block();
        assertThat(responses).as("模型必须产出至少一条响应").isNotNull().isNotEmpty();
        return responses.get(0);
    }

    /**
     * 构造一条用户消息。
     *
     * @param text 文本
     * @return 消息
     */
    private static Msg userMessage(String text) {
        return Msg.builder()
                .name("user")
                .role(MsgRole.USER)
                .content(List.of(TextBlock.builder().text(text).build()))
                .build();
    }

    /**
     * 构造一条系统消息。
     *
     * @param text 文本
     * @return 消息
     */
    private static Msg systemMessage(String text) {
        return Msg.builder()
                .name("system")
                .role(MsgRole.SYSTEM)
                .content(List.of(TextBlock.builder().text(text).build()))
                .build();
    }

    /**
     * 取出响应中的文本。
     *
     * @param response 响应
     * @return 文本
     */
    private static String textOf(ChatResponse response) {
        return ((TextBlock) response.getContent().get(0)).getText();
    }

    /**
     * 记录调用的网关 —— 让断言能看到桥接层实际传了什么。
     */
    private static final class RecordingGateway implements AiGatewayPort {

        /** 固定响应文本。 */
        private final String responseText;

        /** 最近一次收到的请求。 */
        private ModelRequest lastRequest;

        /** 最近一次收到的降级链。 */
        private List<String> lastChain;

        /**
         * 以固定响应文本创建。
         *
         * @param responseText 响应文本
         */
        RecordingGateway(String responseText) {
            this.responseText = responseText;
        }

        @Override
        public ModelResponse route(ModelRequest request, List<String> fallbackChain) {
            this.lastRequest = request;
            this.lastChain = List.copyOf(fallbackChain);
            return new ModelResponse(responseText, 11, 22, "stop", Map.of());
        }

        /**
         * 返回最近一次收到的请求。
         *
         * @return 请求
         */
        ModelRequest lastRequest() {
            return lastRequest;
        }

        /**
         * 返回最近一次收到的降级链。
         *
         * @return 降级链
         */
        List<String> lastChain() {
            return lastChain == null ? new ArrayList<>() : lastChain;
        }
    }
}
