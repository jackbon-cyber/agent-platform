package io.github.itaudio.agentplatform.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.audit.InMemoryAssemblySnapshotStore;
import io.github.itaudio.agentplatform.core.registry.CapabilityConflictException;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 装配门面的行为守护。
 *
 * <p>覆盖：幂等装配、提示词合成写入、审计快照产出与失败留痕。
 */
class AgentAssemblerTest {

    /** 固定时钟，保证快照时间戳可断言。 */
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-11-10T08:00:00Z"), ZoneOffset.UTC);

    @BeforeAll
    static void registerTestModel() {
        // 框架在装配期即解析模型标识 —— 注册一个测试期模型，使装配不依赖外部服务
        TestModel.register();
    }

    @Test
    void shouldProduceAgentHandleForSuccessfullyAssembledSpec() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new SkillCapability("skills"));

        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentHandle handle = assembler.assemble(spec("skills"), new RootContext(spec("skills"), FIXED_CLOCK));

        assertThat(handle).isNotNull();
        assertThat(handle.available()).isTrue();
    }

    @Test
    void shouldAssembleIdempotentlyWithoutDuplicatingTools() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        SkillCapability skill = new SkillCapability("skills");
        RagCapability rag = new RagCapability("rag.generic");
        registry.register(skill);
        registry.register(rag);

        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills", "rag.generic");

        AgentHandle first = assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));
        HarnessAgentBuilder firstBuilder = skill.observedBuilder();
        List<String> firstTools = firstBuilder.declaredToolIds();

        AgentHandle second = assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));
        HarnessAgentBuilder secondBuilder = skill.observedBuilder();
        List<String> secondTools = secondBuilder.declaredToolIds();

        assertThat(first).isNotNull();
        assertThat(second).isNotNull();

        // 两次装配拿到的是<b>不同</b>的构建器实例 —— 否则工具会跨次累积（R-T4 前提）
        assertThat(firstBuilder)
                .as("两次装配必须使用各自全新的构建器实例")
                .isNotSameAs(secondBuilder);

        // 工具集合无重复项
        assertThat(Set.copyOf(firstTools)).hasSize(firstTools.size());
        assertThat(Set.copyOf(secondTools)).hasSize(secondTools.size());
        assertThat(secondTools).containsExactlyInAnyOrderElementsOf(firstTools);
    }

    @Test
    void shouldRejectSpecWithoutIdentityMetadata() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new SkillCapability("skills"));

        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills");
        // 元数据缺失 —— 无标识的智能体本身就是定义错误，不得静默产出 null agentId
        AgentSpec specWithoutMetadata = new AgentSpec(
                "v1",
                "Agent",
                null,
                spec.model(),
                spec.sysPrompt(),
                spec.capabilities(),
                List.of());

        assertThatThrownBy(() -> assembler.assemble(specWithoutMetadata, new RootContext(specWithoutMetadata, FIXED_CLOCK)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("身份标识");
    }

    @Test
    void shouldNotAccumulatePromptFragmentsAcrossAssemblies() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        SkillCapability skill = new SkillCapability("skills");
        registry.register(skill);

        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills");

        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));
        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));
        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));

        // 片段域每次独立 —— 合成结果中技能内容只出现一次，不累积
        String prompt = skill.observedBuilder().sysPrompt();
        assertThat(prompt).isEqualTo("基础提示词\n技能内容");
        assertThat(prompt.split("技能内容", -1)).hasSize(2);
    }

    @Test
    void shouldComposeSystemPromptFromBaseAndCapabilityFragments() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        SkillCapability skill = new SkillCapability("skills");
        registry.register(skill);
        registry.register(new RagCapability("rag.generic"));

        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills", "rag.generic");

        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK));

        assertThat(skill.observedBuilder().sysPrompt()).isEqualTo("""
                基础提示词
                技能内容
                检索内容""");
    }

    @Test
    void shouldProduceSameSystemPromptRegardlessOfCapabilityRegistrationOrder() {
        AgentSpec spec = spec("skills", "rag.generic");

        DefaultCapabilityRegistry registryA = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        SkillCapability skillA = new SkillCapability("skills");
        registryA.register(skillA);
        registryA.register(new RagCapability("rag.generic"));

        DefaultCapabilityRegistry registryB = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        SkillCapability skillB = new SkillCapability("skills");
        registryB.register(new RagCapability("rag.generic"));
        registryB.register(skillB);

        AgentAssembler assemblerA = AgentAssembler.create(registryA, FIXED_CLOCK);
        AgentAssembler assemblerB = AgentAssembler.create(registryB, FIXED_CLOCK);

        assemblerA.assemble(spec, new RootContext(spec, FIXED_CLOCK));
        assemblerB.assemble(spec, new RootContext(spec, FIXED_CLOCK));

        // 合成结果只取决于片段内容与固定优先级，不受注册顺序影响
        assertThat(skillB.observedBuilder().sysPrompt())
                .isEqualTo(skillA.observedBuilder().sysPrompt());
    }

    @Test
    void shouldProduceSnapshotWithRequiredFields() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new SkillCapability("skills"));

        InMemoryAssemblySnapshotStore store = new InMemoryAssemblySnapshotStore();
        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills");

        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK, store));

        Optional<AssemblySnapshot> found = store.findByAgentId("agent");
        assertThat(found).isPresent();

        AssemblySnapshot snapshot = found.orElseThrow();
        assertThat(snapshot.agentId()).isEqualTo("agent");
        assertThat(snapshot.specVersion()).isEqualTo("1.0.0");
        assertThat(snapshot.enabledCapabilities()).containsExactly("skills");
        assertThat(snapshot.effectiveModel()).isEqualTo("gpt-4o");
        assertThat(snapshot.timeouts())
                .containsEntry("execution", Duration.ofMillis(120_000L))
                .containsEntry("session", Duration.ofMillis(1_800_000L));
        assertThat(snapshot.assembledAt()).isEqualTo(Instant.parse("2026-11-10T08:00:00Z"));
    }

    @Test
    void shouldRecordFailureWithoutProducingSuccessSnapshot() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        registry.register(new SkillCapability("skills"));
        registry.register(new ConflictingCapability("rag.generic"));

        InMemoryAssemblySnapshotStore store = new InMemoryAssemblySnapshotStore();
        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec("skills", "rag.generic");

        assertThatThrownBy(() -> assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK, store)))
                .isInstanceOf(CapabilityConflictException.class);

        assertThat(store.findByAgentId("agent")).isEmpty();

        List<AssemblyFailure> failures = store.failures();
        assertThat(failures).hasSize(1);
        assertThat(failures.get(0).agentId()).isEqualTo("agent");
        assertThat(failures.get(0).reason())
                .contains("skills")
                .contains("rag.generic");
        assertThat(failures.get(0).failedAt()).isEqualTo(Instant.parse("2026-11-10T08:00:00Z"));
    }

    @Test
    void shouldSnapshotEmptyCapabilitySetWhenSpecDeclaresNoCapability() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        InMemoryAssemblySnapshotStore store = new InMemoryAssemblySnapshotStore();
        AgentAssembler assembler = AgentAssembler.create(registry, FIXED_CLOCK);
        AgentSpec spec = spec();

        assembler.assemble(spec, new RootContext(spec, FIXED_CLOCK, store));

        assertThat(store.findByAgentId("agent")).isPresent();
        assertThat(store.findByAgentId("agent").orElseThrow().enabledCapabilities()).isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一份最小可用的智能体定义。
     *
     * @param capabilityIds 能力标识列表
     * @return 智能体定义
     */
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

    /** 贡献技能片段的能力。 */
    static final class SkillCapability implements AgentCapability {

        /** 能力标识。 */
        private final String id;

        /** 装配时收到的构建器，用于断言装配结果。 */
        private HarnessAgentBuilder observedBuilder;

        SkillCapability(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            observedBuilder = (HarnessAgentBuilder) builder;
            context.contributePrompt(PromptPriority.SKILL, "技能内容");
            builder.tool("skill.tool", new MapConfig(Map.of()));
        }

        /** 返回装配时收到的构建器。 */
        HarnessAgentBuilder observedBuilder() {
            return observedBuilder;
        }
    }

    /** 贡献检索片段的能力。 */
    static final class RagCapability implements AgentCapability {

        /** 能力标识。 */
        private final String id;

        RagCapability(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            context.contributePrompt(PromptPriority.RAG, "检索内容");
            builder.tool("rag.tool", new MapConfig(Map.of()));
        }
    }

    /** 与 skills 互斥的能力。 */
    static final class ConflictingCapability implements AgentCapability {

        /** 能力标识。 */
        private final String id;

        ConflictingCapability(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Set<String> conflictsWith() {
            return Set.of("skills");
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            builder.tool("conflict.tool", new MapConfig(Map.of()));
        }
    }

    /** 极简的能力配置实现。 */
    static final class MapConfig implements CapabilityConfig {

        /** 配置项。 */
        private final Map<String, Object> options;

        MapConfig(Map<String, Object> options) {
            this.options = options;
        }

        @Override
        public Map<String, Object> options() {
            return options;
        }
    }

    /** 记录动作明细的审计出口。 */
    static final class NoopAudit implements CapabilityAudit {

        @Override
        public void record(String action, String detail) {
            // 测试替身不记录
        }
    }

    /**
     * 测试用的根上下文：持有片段收集列表，子上下文与其共享。
     */
    static final class RootContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 时钟。 */
        private final Clock clock;

        /** 快照存储。 */
        private final AssemblySnapshotStore store;

        /** 片段收集列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        RootContext(AgentSpec spec, Clock clock) {
            this(spec, clock, null);
        }

        RootContext(AgentSpec spec, Clock clock, AssemblySnapshotStore store) {
            this.spec = spec;
            this.clock = clock;
            this.store = store;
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
            return new NoopAudit();
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return store == null ? AssemblySnapshotStore.noop() : store;
        }

        @Override
        public String capabilityId() {
            return null;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (content == null || content.isBlank()) {
                return;
            }
            fragments.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return new ChildContext(this, capabilityId);
        }

        /** 返回时钟。 */
        Clock clock() {
            return clock;
        }
    }

    /** 子上下文：与父上下文共享片段收集列表。 */
    static final class ChildContext implements CapabilityContext {

        /** 父上下文。 */
        private final RootContext parent;

        /** 归属能力标识。 */
        private final String capabilityId;

        ChildContext(RootContext parent, String capabilityId) {
            this.parent = parent;
            this.capabilityId = capabilityId;
        }

        @Override
        public AgentSpec spec() {
            return parent.spec();
        }

        @Override
        public String tenantId() {
            return parent.tenantId();
        }

        @Override
        public CapabilityAudit audit() {
            return parent.audit();
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return parent.snapshotStore();
        }

        @Override
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            parent.contributePrompt(priority, content);
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return parent.promptFragments();
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return new ChildContext(parent, childCapabilityId);
        }
    }
}

