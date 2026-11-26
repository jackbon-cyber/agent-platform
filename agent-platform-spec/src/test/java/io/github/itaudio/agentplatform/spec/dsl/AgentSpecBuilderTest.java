package io.github.itaudio.agentplatform.spec.dsl;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 代码式定义构造器的守护。
 *
 * <p><b>核心断言</b>：代码式定义产出的是<b>与 YAML 解析同构</b>的
 * {@link AgentSpec} —— 同一份数据只有一条通路。
 */
class AgentSpecBuilderTest {

    @Test
    @DisplayName("构造器产出的定义与 YAML 解析结果结构一致")
    void builderProducesTheSameStructureAsTheYamlParser() {
        AgentSpec fromBuilder = new AgentSpecBuilder()
                .metadata("customer-service", "1.0.0", "客户服务智能体", "platform-team")
                .model("openai", "gpt-4.1")
                .sysPrompt("你是一名客户服务助手")
                .capability("memory.shortterm", Map.of("maxMessages", 20))
                .tool("knowledge-search", "ALLOW")
                .build();

        AgentSpec fromYaml = io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parse("""
                apiVersion: v1
                kind: Agent
                metadata:
                  name: customer-service
                  version: 1.0.0
                  description: 客户服务智能体
                  owner: platform-team
                model:
                  provider: openai
                  model: gpt-4.1
                sysPrompt: 你是一名客户服务助手
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                tools:
                  - id: knowledge-search
                    permissionPolicy: ALLOW
                """);

        assertThat(fromBuilder.metadata()).isEqualTo(fromYaml.metadata());
        assertThat(fromBuilder.model().provider()).isEqualTo(fromYaml.model().provider());
        assertThat(fromBuilder.model().model()).isEqualTo(fromYaml.model().model());
        assertThat(fromBuilder.sysPrompt()).isEqualTo(fromYaml.sysPrompt());
        assertThat(fromBuilder.capabilities()).isEqualTo(fromYaml.capabilities());
        assertThat(fromBuilder.tools()).isEqualTo(fromYaml.tools());
    }

    @Test
    @DisplayName("能力声明与 YAML 解析结果用的是同一个类型")
    void capabilityDeclarationsUseTheSameType() {
        AgentSpec spec = new AgentSpecBuilder()
                .metadata("a", "1.0.0", "描述", "owner")
                .model("openai", "gpt-4.1")
                .capability("memory.shortterm", Map.of("maxMessages", 20))
                .build();

        CapabilitySpec capability = spec.capabilities().get(0);

        assertThat(capability)
                .isInstanceOf(CapabilitySpec.class)
                .extracting(CapabilitySpec::id)
                .isEqualTo("memory.shortterm");
    }

    @Test
    @DisplayName("capability 的配置动作可以累积配置项")
    void capabilityConfigurerAccumulatesConfiguration() {
        AgentSpec spec = new AgentSpecBuilder()
                .metadata("a", "1.0.0", "描述", "owner")
                .model("openai", "gpt-4.1")
                .capability("skills", config -> {
                    config.put("enabledSkills", List.of("a", "b"));
                    config.put("requireApproval", Boolean.TRUE);
                })
                .build();

        assertThat(spec.capabilities().get(0).config())
                .containsEntry("enabledSkills", List.of("a", "b"))
                .containsEntry("requireApproval", Boolean.TRUE);
    }

    @Test
    @DisplayName("继承式入口产出与构造器式入口同构的定义")
    void inheritedEntryPointProducesTheSameDefinition() {
        AgentSpecDsl dsl = new AgentSpecDsl() {
            @Override
            protected void configure(AgentSpecBuilder b) {
                b.metadata("a", "1.0.0", "描述", "owner")
                        .model("openai", "gpt-4.1")
                        .capability("memory.shortterm")
                        .tool("search", "ALLOW");
            }
        };

        AgentSpec spec = dsl.spec();

        assertThat(spec.capabilities()).extracting(CapabilitySpec::id).containsExactly("memory.shortterm");
        assertThat(spec.tools()).extracting(ToolSpec::id).containsExactly("search");
        assertThat(new io.github.itaudio.agentplatform.spec.SpecValidator().validate(spec))
                .as("代码式定义同样必须通过平台校验器")
                .isEmpty();
    }

    @Test
    @DisplayName("代码式定义能通过平台校验器的校验")
    void builderOutputPassesThePlatformValidator() {
        AgentSpec spec = new AgentSpecBuilder()
                .metadata("a", "1.0.0", "描述", "owner")
                .model("openai", "gpt-4.1")
                .maxIterations(10)
                .executionTimeout(60_000L)
                .sysPrompt("提示词")
                .capability("skills", config -> config.put("enabledSkills", List.of("s")))
                .tool("search", "ALLOW")
                .build();

        assertThat(new io.github.itaudio.agentplatform.spec.SpecValidator().validate(spec)).isEmpty();
    }

    @Test
    @DisplayName("集成与子智能体声明可由代码式定义产出")
    void builderSupportsIntegrationsAndSubAgents() {
        AgentSpec spec = new AgentSpecBuilder()
                .metadata("a", "1.0.0", "描述", "owner")
                .model("openai", "gpt-4.1")
                .integration("mcp-primary", "mcp", "https://mcp.example.com", Map.of("transport", "SSE"))
                .subAgent("researcher", "检索子智能体", "research@1.2.0", List.of("rag.generic"))
                .build();

        assertThat(spec.integrations()).hasSize(1);
        assertThat(spec.integrations().get(0).id()).isEqualTo("mcp-primary");
        assertThat(spec.subAgents()).hasSize(1);
        assertThat(spec.subAgents().get(0).ref()).isEqualTo("research@1.2.0");
    }
}
