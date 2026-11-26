package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 状态访问器的行为测试。
 *
 * <p>验证「追加消息后短期记忆可见」以及「工作记忆（任务上下文 / 计划模式上下文）
 * 可取到非空句柄」两项要求。
 */
class AgentStateAccessorTest {

    @Test
    void appendedMessageBecomesVisibleInConversationContext() {
        HarnessAgentFacade facade =
                HarnessAgentFacade.create(new HarnessAgentBuilder().name("test-agent").sysPrompt("you are helpful"));

        AgentStateAccessor accessor = facade.stateAccessor();
        accessor.appendToContext("user", "你好");

        List<String> context = accessor.conversationContext();

        assertThat(context).isNotEmpty();
        assertThat(context).anyMatch(text -> text.contains("你好"));
    }

    @Test
    void conversationContextIsEmptyBeforeAnyAppend() {
        HarnessAgentFacade facade = HarnessAgentFacade.create(new HarnessAgentBuilder().name("empty-agent"));

        assertThat(facade.stateAccessor().conversationContext()).isEmpty();
    }

    @Test
    void declaredToolIsRegisteredOnTheFrameworkToolkit() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("tool-agent");
        builder.tool("memory.longterm", config(Map.of("topK", 5)));

        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);

        assertThat(facade.declaredToolIds()).containsExactly("memory.longterm");
        assertThat(facade.build().available()).isTrue();
    }

    @Test
    void declaredToolIsVisibleToTheFrameworkToolkit() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("tool-agent");
        builder.tool("memory.longterm", config(Map.of("topK", 5)));

        assertThat(builder.toolkit().getToolNames()).contains("memory.longterm");
    }

    @Test
    void unboundPlaceholderToolReturnsAnErrorShapedResult() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("tool-agent");
        builder.tool("memory.longterm", config(Map.of("topK", 5)));

        io.agentscope.core.tool.AgentTool tool = builder.toolkit().getTool("memory.longterm");

        assertThat(tool).isNotNull();
        ToolResultBlock result = tool.callAsync(null).block();
        assertThat(result).isNotNull();
        assertThat(result.getState())
                .as("未绑定实现的占位工具必须返回错误形状（ERROR），否则未绑定状态会被静默吞掉")
                .isEqualTo(ToolResultState.ERROR);
        assertThat(result.getState()).isNotEqualTo(ToolResultState.SUCCESS);
    }

    @Test
    void unboundPlaceholderToolResultMentionsTheToolAndItsConfiguration() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("tool-agent");
        builder.tool("memory.longterm", config(Map.of("topK", 5)));

        ToolResultBlock result = builder.toolkit().getTool("memory.longterm").callAsync(null).block();

        assertThat(result).isNotNull();
        assertThat(result.getOutput()).isNotEmpty();
        assertThat(result.getOutput().get(0)).isInstanceOf(TextBlock.class);
        assertThat(((TextBlock) result.getOutput().get(0)).getText())
                .contains("memory.longterm")
                .contains("topK");
    }

    @Test
    void declaredToolConfigurationIsRetained() {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        builder.tool("memory.longterm", config(Map.of("topK", 5)));

        assertThat(builder.declaredTools())
                .containsOnlyKeys("memory.longterm");
        assertThat(builder.declaredTools().get("memory.longterm").option("topK")).isEqualTo("5");
    }

    @Test
    void facadeIsReachableThroughTheFrameworkFreeSpiInterface() {
        AgentBuilder spiBuilder = new HarnessAgentBuilder().name("spi-agent");

        HarnessAgentFacade facade = HarnessAgentFacade.create(spiBuilder);

        assertThat(facade).isNotNull();
        assertThat(facade.build().available()).isTrue();
        assertThat(facade.stateAccessor()).isNotNull();
    }

    @Test
    void buildReturnsATypedPlatformHandleInsteadOfAnErasedObject() {
        // Minor-1：build() 先前返回 Object（类型擦除）——
        // 调用方能拿到「说不清是什么」的对象并自行强转回框架类型。
        // 现在返回平台类型 AgentHandle，框架智能体完全藏在实现类内部。
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("handle-agent");

        HarnessAgentFacade facade = HarnessAgentFacade.create(builder);
        AgentHandle handle = facade.build();

        assertThat(handle).isNotNull();
        assertThat(handle.available()).isTrue();
        assertThat(handle.name()).isEqualTo("handle-agent");
        assertThat(handle.description()).isNotNull();
    }

    @Test
    void theHandleNeverExposesTheFrameworkAgentType() {
        // 守护：句柄的实现类可以持有框架智能体，但其公开签名不得出现框架类型。
        HarnessAgentBuilder builder = new HarnessAgentBuilder().name("guard-agent");

        AgentHandle handle = HarnessAgentFacade.create(builder).build();

        assertThat(handle.getClass().getDeclaredMethods())
                .as("句柄的公开方法不得返回框架类型")
                .allSatisfy(method -> {
                    assertThat(method.getReturnType().getName()).doesNotStartWith("io.agentscope");
                    for (Class<?> parameterType : method.getParameterTypes()) {
                        assertThat(parameterType.getName()).doesNotStartWith("io.agentscope");
                    }
                });
    }

    @Test
    void frameworkFreeBuilderYieldsAnEmptyFacadeWithoutThrowing() {
        AgentBuilder frameworkFreeBuilder = new AgentBuilder() {
            @Override
            public AgentBuilder name(String name) {
                return this;
            }

            @Override
            public AgentBuilder sysPrompt(String sysPrompt) {
                return this;
            }

            @Override
            public AgentBuilder model(String model) {
                return this;
            }

            @Override
            public AgentBuilder tool(String toolId, CapabilityConfig config) {
                return this;
            }
        };

        HarnessAgentFacade facade = HarnessAgentFacade.create(frameworkFreeBuilder);

        assertThat(facade.build().available())
                .as("无框架实现时，句柄必须报告为不可用")
                .isFalse();
        assertThat(facade.declaredToolIds()).isEmpty();
        assertThat(facade.stateAccessor().conversationContext()).isEmpty();
        assertThat(facade.stateAccessor().summary()).isNull();
    }

    @Test
    void nullBuilderIsRejected() {
        assertThatThrownBy(() -> HarnessAgentFacade.create(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AgentBuilder");
    }

    @Test
    void appendingNullTextIsRejected() {
        HarnessAgentFacade facade = HarnessAgentFacade.create(new HarnessAgentBuilder().name("test-agent"));

        assertThatThrownBy(() -> facade.stateAccessor().appendToContext("user", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void appendedRoleIsNormalizedToTheFrameworkRole() {
        HarnessAgentFacade facade = HarnessAgentFacade.create(new HarnessAgentBuilder().name("test-agent"));

        facade.stateAccessor().appendToContext("ASSISTANT", "助手消息");
        facade.stateAccessor().appendToContext("system", "系统消息");
        facade.stateAccessor().appendToContext("unknown-role", "用户消息");

        List<String> context = facade.stateAccessor().conversationContext();

        assertThat(context).hasSize(3);
        assertThat(context.get(0)).contains("助手消息");
        assertThat(context.get(1)).contains("系统消息");
        assertThat(context.get(2)).contains("用户消息");
    }

    /**
     * 构造一份最小的能力配置。
     *
     * @param options 配置项
     * @return 能力配置
     */
    private static CapabilityConfig config(Map<String, Object> options) {
        return () -> options;
    }
}
