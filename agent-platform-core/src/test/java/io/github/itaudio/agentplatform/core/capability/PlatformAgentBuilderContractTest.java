package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.multiagent.MultiAgentCapability;
import io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability;
import io.github.itaudio.agentplatform.core.capability.tracing.TracingCapability;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.InMemoryTaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.SubAgentSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 平台侧构建契约下沉到 SPI 后的装配能力守护（R-T4-F6）。
 *
 * <p><b>核心断言</b>：记忆、权限、追踪这四类能力只依赖 SPI 的
 * {@link PlatformAgentBuilder} 契约 —— 一个<b>纯 SPI 替身</b>
 * （不含任何框架类型）也能装配它们。
 *
 * <p>这条守护的意义在于：若能力再次退化为依赖 adapter 的具体构建器类型，
 * 纯 SPI 替身将无法装配，测试即失败 ——
 * 也就不会出现「Task 3 引入的纯 SPI 替身无法装配这四个能力」这一回归。
 */
class PlatformAgentBuilderContractTest {

    @Test
    void pureSpiDoubleCanAssembleTheFourPlatformCapabilities() {
        ShortTermMemoryCapability shortTerm = new ShortTermMemoryCapability();
        WorkingMemoryCapability working = new WorkingMemoryCapability();
        PermissionCapability permission = new PermissionCapability();
        TracingCapability tracing = new TracingCapability();

        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(shortTerm);
        registry.register(working);
        registry.register(permission);
        registry.register(tracing);

        AgentSpec spec = spec(
                "memory.shortterm",
                "memory.working",
                "permission",
                "tracing");
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.builder())
                .as("纯 SPI 替身必须能承载这四类能力")
                .isInstanceOf(PureSpiBuilder.class);
    }

    @Test
    void pureSpiDoubleReceivesThePermissionPolicy() {
        PermissionCapability permission = new PermissionCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(permission);

        AgentSpec spec = spec("permission");
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        PureSpiBuilder builder = (PureSpiBuilder) assembly.builder();

        assertThat(builder.policy).isEqualTo(PermissionPolicy.DENY);
    }

    @Test
    void pureSpiDoubleProvidesWorkingMemoryPorts() {
        WorkingMemoryCapability working = new WorkingMemoryCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(working);

        AgentSpec spec = spec("memory.working");
        registry.assemble(spec, context(spec));

        assertThat(working.port()).isNotNull();
        working.port().write("task-1", "step", "drafting");
        assertThat(working.port().read("task-1", "step")).contains("drafting");
    }

    @Test
    void pureSpiDoubleProvidesShortTermMemoryPorts() {
        ShortTermMemoryCapability shortTerm = new ShortTermMemoryCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(shortTerm);

        AgentSpec spec = spec("memory.shortterm");
        registry.assemble(spec, context(spec));

        ShortTermMemoryPort port = shortTerm.port();
        assertThat(port).isNotNull();
        port.append("session-a", "user", "你好");
        assertThat(port.conversationContext("session-a")).anyMatch(text -> text.contains("你好"));
    }

    @Test
    void pureSpiDoubleReceivesTheTracingRequest() {
        TracingCapability tracing = new TracingCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(tracing);

        AgentSpec spec = spec("tracing", Map.of("exporter", "OTLP"));
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        PureSpiBuilder builder = (PureSpiBuilder) assembly.builder();

        assertThat(builder.tracingEnabled).isTrue();
    }

    @Test
    void pureSpiDoubleReceivesNoTracingRequestWithoutExporter() {
        // R-T4-F11：无导出后端时完全不挂载中间件。
        TracingCapability tracing = new TracingCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(tracing);

        AgentSpec spec = spec("tracing");
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        PureSpiBuilder builder = (PureSpiBuilder) assembly.builder();

        assertThat(builder.tracingEnabled).isFalse();
    }

    @Test
    void pureSpiDoubleReceivesTheSubAgentDeclarations() {
        // 多智能体能力同样只依赖 SPI 契约 ——
        // 一个连 subagents(...) 都没覆盖的替身也不该导致装配失败。
        MultiAgentCapability multiAgent = new MultiAgentCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(multiAgent);

        AgentSpec spec = specWithSubAgent();
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.builder())
                .as("纯 SPI 替身必须能承载多智能体能力")
                .isInstanceOf(PureSpiBuilder.class);
    }

    @Test
    void aSpiDoubleThatOverridesSubagentsReceivesTheDeclarations() {
        // 覆盖了 subagents(...) 的替身必须收到平台契约声明 ——
        // 且收到的类型是平台类型，不含任何框架类型。
        MultiAgentCapability multiAgent = new MultiAgentCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingSpiBuilder::new);
        registry.register(multiAgent);

        AgentSpec spec = specWithSubAgent();
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        RecordingSpiBuilder builder = (RecordingSpiBuilder) assembly.builder();

        assertThat(builder.subAgents)
                .as("覆盖了 subagents(...) 的替身必须收到声明")
                .isNotNull()
                .hasSize(1);
        assertThat(builder.subAgents.get(0).name()).isEqualTo("researcher");
    }

    @Test
    void aSpiDoubleThatDoesNotOverrideSubagentsStillAssembles() {
        // default 空实现的直接验证：没覆盖 subagents(...) 的替身
        // 装配时收到 default 空实现 —— 装配不失败，也没有声明丢失的报错。
        MultiAgentCapability multiAgent = new MultiAgentCapability();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PureSpiBuilder::new);
        registry.register(multiAgent);

        AgentSpec spec = specWithSubAgent();
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.builder()).isNotNull();
    }

    // ---- 纯 SPI 替身 ----------------------------------------------------------------

    /**
     * 记录子智能体声明的 SPI 替身 —— 覆盖了 {@code subagents(...)}。
     *
     * <p>与 {@link PureSpiBuilder} 的区别：后者<b>不</b>覆盖该方法
     * （验证 default 空实现让装配不失败），本类覆盖它
     * （验证声明确实以平台契约的形式送达）。
     */
    private static final class RecordingSpiBuilder extends PureSpiBuilder {

        /** 收到的子智能体声明。 */
        private List<SubAgentDeclaration> subAgents;

        @Override
        public PlatformAgentBuilder subagents(List<SubAgentDeclaration> declarations) {
            this.subAgents = declarations == null ? null : List.copyOf(declarations);
            return this;
        }
    }

    /**
     * 纯 SPI 替身 —— 只实现 SPI 契约，<b>不含任何框架类型</b>。
     *
     * <p>它的存在证明：能力对构建器的依赖只落在 SPI 契约上，
     * 而非某个具体实现。
     */
    private static class PureSpiBuilder implements PlatformAgentBuilder {

        /** 收到的权限策略。 */
        private PermissionPolicy policy;

        /** 收到的逐工具策略。 */
        private Map<String, PermissionPolicy> perTool = Map.of();

        /** 收到的已知工具名清单。 */
        private List<String> knownTools = List.of();

        /** 收到的 MCP 工具。 */
        private List<McpToolDescriptor> mcpTools = List.of();

        /** 是否收到追踪请求。 */
        private boolean tracingEnabled;

        /** 短期记忆端口。 */
        private final ShortTermMemoryPort shortTermMemory = new InMemoryShortTermMemoryPort();

        /** 工作记忆端口。 */
        private WorkingMemoryPort workingMemory = new InMemoryWorkingMemoryPort(new InMemoryTaskMemoryStore());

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
        public PlatformAgentBuilder mcpTools(List<McpToolDescriptor> tools, McpToolInvoker invoker) {
            this.mcpTools = tools == null ? List.of() : List.copyOf(tools);
            return this;
        }

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
            this.policy = policy;
            this.perTool = perTool == null ? Map.of() : Map.copyOf(perTool);
            return this;
        }

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy, Map<String, PermissionPolicy> perTool, List<String> knownTools) {
            this.policy = policy;
            this.perTool = perTool == null ? Map.of() : Map.copyOf(perTool);
            this.knownTools = knownTools == null ? List.of() : List.copyOf(knownTools);
            return this;
        }

        @Override
        public PlatformAgentBuilder tracing() {
            this.tracingEnabled = true;
            return this;
        }

        @Override
        public PlatformAgentBuilder onAgentReady(Runnable hook) {
            hook.run();
            return this;
        }

        @Override
        public ShortTermMemoryPort shortTermMemory() {
            return shortTermMemory;
        }

        @Override
        public WorkingMemoryPort workingMemory(TaskMemoryStore store) {
            // 端口与能力共用同一份存储 —— 替身同样遵守该契约。
            if (store == null) {
                throw new IllegalArgumentException("任务级记忆存储不能为空");
            }
            this.workingMemory = new InMemoryWorkingMemoryPort(store);
            return this.workingMemory;
        }    }

    /** 替身用的内存短期记忆端口。 */
    private static final class InMemoryShortTermMemoryPort implements ShortTermMemoryPort {

        /** 会话标识 → 消息列表。 */
        private final Map<String, List<String>> sessions = new LinkedHashMap<>();

        @Override
        public void append(String sessionId, String role, String text) {
            sessions.computeIfAbsent(sessionId, key -> new ArrayList<>()).add(text);
        }

        @Override
        public List<String> conversationContext(String sessionId) {
            return List.copyOf(sessions.getOrDefault(sessionId, List.of()));
        }

        @Override
        public List<String> conversationContext() {
            return conversationContext("default");
        }
    }

    /** 替身用的内存工作记忆端口。 */
    private static final class InMemoryWorkingMemoryPort implements WorkingMemoryPort {

        /** 任务级键值中间态存储 —— 与能力持有的是同一实例。 */
        private final TaskMemoryStore store;

        /** 任务标识 → 任务清单。 */
        private final Map<String, List<TaskItem>> tasks = new LinkedHashMap<>();

        /** 当前任务标识。 */
        private String currentTaskId;

        InMemoryWorkingMemoryPort(TaskMemoryStore store) {
            this.store = store;
        }

        @Override
        public void bindCurrentTask(String taskId) {
            this.currentTaskId = taskId;
        }

        @Override
        public void unbindCurrentTask() {
            this.currentTaskId = null;
        }

        @Override
        public Optional<String> currentTaskId() {
            return Optional.ofNullable(currentTaskId);
        }

        @Override
        public List<String> defaultRecallTaskIds() {
            return currentTaskId == null ? List.of() : List.of(currentTaskId);
        }

        @Override
        public List<TaskItem> tasks(String taskId) {
            return List.copyOf(tasks.getOrDefault(taskId, List.of()));
        }

        @Override
        public void addTask(String taskId, TaskItem item) {
            tasks.computeIfAbsent(taskId, key -> new ArrayList<>()).add(item);
        }

        @Override
        public boolean removeTask(String taskId, String subject) {
            List<TaskItem> items = tasks.get(taskId);
            if (items == null) {
                return false;
            }
            return items.removeIf(item -> item.subject().equals(subject));
        }

        @Override
        public boolean planModeActive(String taskId) {
            return false;
        }

        @Override
        public void setPlanModeActive(String taskId, boolean active) {
            // 替身不维护计划模式状态
        }

        @Override
        public Optional<String> read(String taskId, String key) {
            return store.get(taskId, key);
        }

        @Override
        public void write(String taskId, String key, String value) {
            store.put(taskId, key, value);
        }

        @Override
        public void clearTask(String taskId) {
            store.clearTask(taskId);
            tasks.remove(taskId);
            if (taskId.equals(currentTaskId)) {
                currentTaskId = null;
            }
        }
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String id : capabilityIds) {
            capabilities.add(new CapabilitySpec(id, Map.of()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份带能力配置的定义。 */
    private static AgentSpec spec(String capabilityId, Map<String, Object> config) {        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec(capabilityId, config)),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份含多智能体能力与子智能体声明的定义。 */
    private static AgentSpec specWithSubAgent() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec(
                        "multiagent",
                        Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"))),
                List.of(),
                List.of(),
                List.of(new SubAgentSpec("researcher", "负责检索", "researcher@1.0.0", List.of())),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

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
