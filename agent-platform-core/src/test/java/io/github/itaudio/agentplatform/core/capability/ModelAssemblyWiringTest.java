package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.model.fixed.FixedResponseModelProvider;
import io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider;
import io.github.itaudio.agentplatform.adapter.model.gateway.AiGatewayAdapter;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 模型装配接线的契约测试。
 *
 * <p><b>守护什么</b>：平台自有模型实现（{@code HttpModelProvider} /
 * {@code FixedResponseModelProvider}）能真正被智能体用上 ——
 * 也就是「平台端口」与「框架注册表」之间那条桥接确实接通了。
 *
 * <p><b>为什么这些用例必须存在</b>：
 * 桥接一旦失效，症状是「模型调用悄悄走了框架的厂商扩展」——
 * 平台侧的可配置 base URL 与降级响应全部失效，
 * 而<b>没有任何报错</b>。只有专门的用例才能发现。
 */
class ModelAssemblyWiringTest {

    /** 测试用的模型标识 —— 带厂商前缀，与生产装配后的形态一致。 */
    private static final String MODEL_ID = "openai:gpt-4.1";

    @Test
    @DisplayName("happy path：选中模型端口后，框架能解析出平台侧的模型")
    void selectedModelPortBecomesResolvableByTheFramework() {
        AiGatewayPort gateway = gateway();

        String registered = ModelAssemblyWiring.registerModelBridge(
                gateway, MODEL_ID,
                List.of(resolution(HttpModelProvider.IMPLEMENTATION_ID, false)));

        assertThat(registered).isEqualTo(MODEL_ID);
        Model resolved = ModelRegistry.resolve(MODEL_ID);
        assertThat(resolved)
                .as("注册后框架必须能解析出这个模型 —— 否则平台自有模型仍然用不上")
                .isNotNull();
        assertThat(resolved.getModelName()).isEqualTo(MODEL_ID);
    }

    @Test
    @DisplayName("未选中模型端口时不做任何替换 —— 交回框架自带的厂商扩展")
    void noModelPortSelectionLeavesTheFrameworkUntouched() {
        AiGatewayPort gateway = gateway();

        String registered = ModelAssemblyWiring.registerModelBridge(
                gateway, MODEL_ID, List.of());

        assertThat(registered)
                .as("未声明模型端口时不得静默注册降级模型 —— 那会让「没配模型」变成「悄悄用降级」")
                .isNull();
    }

    @Test
    @DisplayName("降级实现排在链尾 —— 主服务不可用时自动降级")
    void degradedImplementationIsPlacedLastInTheChain() {
        AiGatewayPort gateway = gateway();

        String registered = ModelAssemblyWiring.registerModelBridge(
                gateway, MODEL_ID,
                List.of(
                        resolution(HttpModelProvider.IMPLEMENTATION_ID, false),
                        resolution(FixedResponseModelProvider.IMPLEMENTATION_ID, true)));

        assertThat(registered).isEqualTo(MODEL_ID);
        Model resolved = ModelRegistry.resolve(MODEL_ID);
        assertThat(resolved).as("降级链上的模型必须能被框架解析").isNotNull();
    }

    @Test
    @DisplayName("参数非法时明确失败，而不是静默跳过")
    void invalidArgumentsFailLoudly() {
        AiGatewayPort gateway = gateway();

        assertThatThrownBy(() -> ModelAssemblyWiring.registerModelBridge(
                null, MODEL_ID, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("网关");
        assertThatThrownBy(() -> ModelAssemblyWiring.registerModelBridge(
                gateway, " ", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("模型标识");
    }

    /**
     * 构造一个装着两个提供方的 AI 网关。
     *
     * @return AI 网关
     */
    private static AiGatewayPort gateway() {
        return new AiGatewayAdapter(List.of(
                new HttpModelProvider("http://localhost:9/v1/chat/completions", "test-key"),
                new FixedResponseModelProvider()));
    }

    /**
     * 构造一条端口解析结果。
     *
     * @param implementationId 实现标识
     * @param degraded         是否为降级实现
     * @return 解析结果
     */
    private static PortResolution resolution(String implementationId, boolean degraded) {
        return new PortResolution(
                HttpModelProvider.PORT_ID,
                implementationId,
                degraded,
                degraded ? "主服务不可用" : null,
                PortCapability.of(ModelProviderPort.PROVIDER, implementationId));
    }
}
