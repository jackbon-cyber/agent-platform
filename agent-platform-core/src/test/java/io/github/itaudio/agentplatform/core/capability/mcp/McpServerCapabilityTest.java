package io.github.itaudio.agentplatform.core.capability.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.mcp.McpServerToolDefinition;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 服务端扩展接入点的行为守护 —— 覆盖 tasks.md 6.8。
 *
 * <p><b>本期范围</b>：声明识别 + 工具参数定义校验 + 「尚未实现」的可见性。
 * <b>推迟至后续变更（P3）</b>：完整的 MCP 服务端。
 */
class McpServerCapabilityTest {

    @Test
    @DisplayName("6.8 声明后能识别该扩展能力已被声明（不配置对外暴露工具时）")
    void declaredExtensionIsRecognised() {
        McpServerCapability capability = new McpServerCapability();

        assertThat(capability.declared()).isFalse();

        capability.apply(context(spec(Map.of())), new NoopBuilder());

        assertThat(capability.declared()).isTrue();
    }

    @Test
    @DisplayName("6.8 未声明时不提供服务端端点且无额外开销：全部入口不可用")
    void undeclaredExtensionIsInert() {
        McpServerCapability capability = new McpServerCapability();

        assertThat(capability.declared()).isFalse();
        assertThatThrownBy(capability::exposedTools)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未被装配");
        assertThatThrownBy(capability::namespace)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("6.8 合法的参数定义通过校验（纯声明识别场景下不挂载任何服务端端点）")
    void validParameterDefinitionsPassValidation() {
        McpServerCapability capability = new McpServerCapability();

        // validate 只做校验，不要求装配成功。
        capability.validate(context(spec(exposedTools(toolDefinition()))));

        // 纯声明识别（不配 exposedTools）时 apply 成功。
        capability.apply(context(spec(Map.of())), new NoopBuilder());
        assertThat(capability.declared()).isTrue();
    }

    @Test
    @DisplayName("6.8 配置了对外暴露的工具时，装配期给「服务端端点尚未实现」的可定位错误")
    void exposingToolsFailsAssemblyWithLocatableNotImplementedError() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.apply(
                context(spec(exposedTools(toolDefinition()))), new NoopBuilder()))
                .isInstanceOf(McpServerNotImplementedException.class)
                .hasMessageContaining("mcp.server")
                .hasMessageContaining("尚未实现")
                .hasMessageContaining("P3");
    }

    @Test
    @DisplayName("6.8 「尚未实现」的装配失败不留下已装配状态（装配失败必须无残留）")
    void notImplementedFailureLeavesNoAssembledState() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.apply(
                context(spec(exposedTools(toolDefinition()))), new NoopBuilder()))
                .isInstanceOf(McpServerNotImplementedException.class);

        assertThat(capability.declared()).isFalse();
        assertThatThrownBy(capability::exposedTools)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("6.8 缺少参数定义时拒绝注册并给出可定位的错误（含工具名）")
    void missingParameterDefinitionIsRejectedWithLocatableError() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.validate(
                context(spec(exposedTools(Map.of("name", "search"))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("search")
                .hasMessageContaining("参数定义");
    }

    @Test
    @DisplayName("6.8 参数定义格式非法时拒绝注册并给出可定位的错误（含工具名与问题）")
    void malformedParameterDefinitionIsRejectedWithLocatableError() {
        McpServerCapability capability = new McpServerCapability();

        // type 缺失。
        assertThatThrownBy(() -> capability.validate(context(spec(exposedTools(
                Map.of("name", "search", "parameters", Map.of("properties", Map.of())))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("search")
                .hasMessageContaining("type");

        // type 取值非法。
        assertThatThrownBy(() -> capability.validate(context(spec(exposedTools(
                Map.of("name", "search", "parameters", Map.of("type", "blob")))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("search")
                .hasMessageContaining("不在合法集合内");

        // type 为 object 却缺 properties。
        assertThatThrownBy(() -> capability.validate(context(spec(exposedTools(
                Map.of("name", "search", "parameters", Map.of("type", "object")))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("search")
                .hasMessageContaining("properties");

        // parameters 不是映射。
        assertThatThrownBy(() -> capability.validate(context(spec(exposedTools(
                Map.of("name", "search", "parameters", "not-a-map"))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("search")
                .hasMessageContaining("格式非法");
    }

    @Test
    @DisplayName("6.8 非法参数定义不会留下可运行的装配结果")
    void invalidDefinitionsLeaveNoAssembledState() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.validate(
                context(spec(exposedTools(Map.of("name", "search"))))))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(capability.declared()).isFalse();
    }

    @Test
    @DisplayName("尚未生效的键（两个超时与传输方式）被装配期显式拒绝，绝不静默接受")
    void pendingConfigKeysAreExplicitlyRejected() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.validate(context(spec(Map.of("timeoutMillis", 1000)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeoutMillis")
                .hasMessageContaining("尚未实现");

        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("initializationTimeoutMillis", 1000)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("initializationTimeoutMillis")
                .hasMessageContaining("尚未实现");

        assertThatThrownBy(() -> capability.validate(context(spec(Map.of("transport", "SSE")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("transport")
                .hasMessageContaining("尚未实现");

        // 装配期同样拒绝。
        assertThatThrownBy(() -> capability.apply(
                context(spec(Map.of("timeoutMillis", 1000))), new NoopBuilder()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("尚未实现");
    }

    @Test
    @DisplayName("待生效键与生效键的并集恰好等于 schema 登记的全部键")
    void effectiveAndPendingKeysCoverTheSchemaExactly() {
        assertThat(McpServerCapability.EFFECTIVE_CONFIG_KEYS)
                .containsExactlyInAnyOrder(
                        McpServerCapability.CONFIG_NAMESPACE,
                        McpServerCapability.CONFIG_EXPOSED_TOOLS);
        assertThat(McpServerCapability.PENDING_CONFIG_KEYS)
                .containsExactlyInAnyOrder(
                        McpServerCapability.CONFIG_TIMEOUT_MILLIS,
                        McpServerCapability.CONFIG_INITIALIZATION_TIMEOUT_MILLIS,
                        McpServerCapability.CONFIG_TRANSPORT);
    }

    @Test
    @DisplayName("命名空间在声明后可读出")
    void namespaceIsReadableAfterDeclaration() {
        McpServerCapability capability = new McpServerCapability();

        capability.apply(context(spec(Map.of("namespace", "DEFAULT"))), new NoopBuilder());

        assertThat(capability.namespace()).isEqualTo("DEFAULT");
    }

    @Test
    @DisplayName("非法的命名空间取值在装配期被拒绝")
    void illegalNamespaceIsRejected() {
        McpServerCapability capability = new McpServerCapability();

        assertThatThrownBy(() -> capability.validate(context(spec(Map.of("namespace", "OTHER")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("namespace");
    }

    // ---- 夹具 -----------------------------------------------------------------------

    /**
     * 构造一个只含 {@code mcp.server} 能力声明的智能体定义。
     *
     * @param config 能力配置
     * @return 智能体定义
     */
    private static AgentSpec spec(Map<String, Object> config) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("mcp-server-agent", "1.0.0", "描述", "负责人"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "你是助手",
                List.of(new CapabilitySpec("mcp.server", config)),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /**
     * 构造一个能力执行上下文。
     *
     * @param spec 智能体定义
     * @return 能力执行上下文
     */
    private static CapabilityContext context(AgentSpec spec) {
        return new StubContext(spec);
    }

    /**
     * 构造一个合法的工具定义。
     *
     * @return 工具定义映射
     */
    private static Map<String, Object> toolDefinition() {
        return Map.of(
                "name", "search",
                "description", "搜索",
                "parameters", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "query", Map.of("type", "string"))));
    }

    /**
     * 把工具定义包进 {@code exposedTools} 配置键。
     *
     * @param toolDefinition 工具定义
     * @return 能力配置映射
     */
    private static Map<String, Object> exposedTools(Map<String, Object> toolDefinition) {
        return Map.of("exposedTools", List.of(toolDefinition));
    }

    /**
     * 不做任何事的构建器替身 —— 本能力不挂载任何服务端端点。
     */
    private static final class NoopBuilder implements PlatformAgentBuilder {

        @Override
        public PlatformAgentBuilder mcpTools(List<McpToolDescriptor> tools, McpToolInvoker invoker) {
            return this;
        }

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

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
            return this;
        }

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy,
                Map<String, PermissionPolicy> perTool,
                List<String> knownTools) {
            return this;
        }

        @Override
        public PlatformAgentBuilder tracing() {
            return this;
        }

        @Override
        public PlatformAgentBuilder onAgentReady(Runnable hook) {
            return this;
        }

        @Override
        public ShortTermMemoryPort shortTermMemory() {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkingMemoryPort workingMemory(TaskMemoryStore store) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * 能力执行上下文的最小替身。
     */
    private static final class StubContext implements CapabilityContext {

        /** 智能体定义。 */
        private final AgentSpec spec;

        StubContext(AgentSpec spec) {
            this.spec = spec;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-a";
        }

        @Override
        public CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.of();
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return this;
        }
    }
}
