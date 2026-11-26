package io.github.itaudio.agentplatform.core.capability.multiagent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.SubAgentSpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 多智能体能力的<b>端到端</b>守护 —— 从 YAML 定义到框架构建器的完整链路。
 *
 * <p><b>与单元测试的分工</b>：{@code MultiAgentCapabilityTest} 逐个断言
 * 能力的行为；本测试走<b>真实解析器 + 真实注册表 + 真实 adapter 构建器</b>，
 * 断言「用户在 YAML 里写的东西确实一路走到框架构建器上」。
 *
 * <p><b>这道守护堵住的缺口</b>：若 YAML 解析器不读新字段
 * （{@code tools} / {@code exposeToUser} / {@code maxIters}），
 * 能力侧的翻译就会拿到空值 —— 而能力单测直接构造 {@code AgentSpec}，
 * <b>发现不了</b>这个缺口。只有端到端链路才暴露。
 */
class MultiAgentEndToEndTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("YAML 里声明的子智能体必须一路走到框架构建器上，字段不丢失")
    void yamlDeclaredSubAgentsReachTheBuilderIntact() {
        AgentSpec spec = io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parse("""
                apiVersion: v1
                kind: Agent
                metadata:
                  name: multi-agent-demo
                  version: 1.0.0
                  description: 多智能体端到端演示
                  owner: platform-team
                model:
                  provider: openai
                  model: gpt-4o
                sysPrompt: 你是一个协作型助手。
                capabilities:
                  - id: multiagent
                    config:
                      maxDepth: 1
                      maxAgents: 4
                      strategy: PARALLEL
                tools:
                  - id: knowledge-search
                    permissionPolicy: ALLOW
                    config: {}
                subAgents:
                  - name: researcher
                    description: 负责深度检索的子智能体
                    ref: researcher@1.0.0
                    capabilities:
                      - rag.generic
                    tools:
                      - knowledge-search
                    exposeToUser: true
                    maxIters: 4
                """);

        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new MultiAgentCapability());

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        HarnessAgentBuilder builder = (HarnessAgentBuilder) assembly.builder();

        assertThat(builder.declaredSubAgents())
                .as("YAML 声明的子智能体必须被登记到构建器上")
                .hasSize(1);

        var declared = builder.declaredSubAgents().get(0);
        assertThat(declared.name()).isEqualTo("researcher");
        assertThat(declared.description()).isEqualTo("负责深度检索的子智能体");
        assertThat(declared.ref()).isEqualTo("researcher@1.0.0");
        assertThat(declared.capabilityIds()).containsExactly("rag.generic");
        assertThat(declared.toolNames())
                .as("YAML 里的 tools 字段必须被解析并传递到平台契约")
                .containsExactly("knowledge-search");
        assertThat(declared.exposeToUser())
                .as("YAML 里的 exposeToUser 字段必须被解析并传递")
                .isTrue();
        assertThat(declared.maxIters())
                .as("YAML 里的 maxIters 字段必须被解析并传递")
                .isEqualTo(4);
        assertThat(declared.inheritParentPermissions())
                .as("权限继承恒为开启")
                .isTrue();
    }

    @Test
    @DisplayName("YAML 里的编排策略必须真实生效到提示词")
    void yamlStrategyReachesThePrompt() {
        AgentSpec spec = io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parse("""
                apiVersion: v1
                kind: Agent
                metadata:
                  name: multi-agent-demo
                  version: 1.0.0
                  description: 多智能体端到端演示
                  owner: platform-team
                model:
                  provider: openai
                  model: gpt-4o
                sysPrompt: 你是一个协作型助手。
                capabilities:
                  - id: multiagent
                    config:
                      strategy: PARALLEL
                subAgents:
                  - name: researcher
                    description: 负责深度检索的子智能体
                    ref: researcher@1.0.0
                """);

        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new MultiAgentCapability());

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        String manifest = assembly.promptFragments().stream()
                .filter(fragment -> fragment.priority() == PromptPriority.SUBAGENT)
                .map(PromptFragment::content)
                .findFirst()
                .orElseThrow();

        assertThat(manifest)
                .as("YAML 里写的 PARALLEL 策略必须出现在提示词中")
                .contains("并行编排")
                .contains("researcher");
    }

    @Test
    @DisplayName("YAML 里声明了父级没有的工具时，装配期被拒绝")
    void yamlDeclaredPrivilegeEscalationIsRejected() {
        AgentSpec spec = io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parse("""
                apiVersion: v1
                kind: Agent
                metadata:
                  name: multi-agent-demo
                  version: 1.0.0
                  description: 多智能体端到端演示
                  owner: platform-team
                model:
                  provider: openai
                  model: gpt-4o
                sysPrompt: 你是一个协作型助手。
                capabilities:
                  - id: multiagent
                    config: {}
                tools:
                  - id: knowledge-search
                    permissionPolicy: ALLOW
                    config: {}
                subAgents:
                  - name: researcher
                    description: 负责深度检索的子智能体
                    ref: researcher@1.0.0
                    tools:
                      - execute-shell
                """);

        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new MultiAgentCapability());

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> registry.assemble(spec, context(spec)))
                .as("YAML 里的越权工具声明必须在装配期被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execute-shell");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        List<PromptFragment> fragments = new ArrayList<>();
        return new Context(spec, null, fragments);
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        private final AgentSpec spec;
        private final String capabilityId;
        private final List<PromptFragment> shared;

        Context(AgentSpec spec, String capabilityId, List<PromptFragment> shared) {
            this.spec = spec;
            this.capabilityId = capabilityId;
            this.shared = shared;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-1";
        }

        @Override
        public CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return AssemblySnapshotStore.noop();
        }

        @Override
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority == null || content == null || content.isBlank()) {
                return;
            }
            shared.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(shared);
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return new Context(spec, childCapabilityId, shared);
        }
    }
}
