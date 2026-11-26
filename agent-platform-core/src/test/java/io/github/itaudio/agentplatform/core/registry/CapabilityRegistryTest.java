package io.github.itaudio.agentplatform.core.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.AssemblyFragments;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 能力注册表的行为守护。
 *
 * <p>覆盖：注册去重、契约表约束、依赖拓扑排序、缺失依赖检测、互斥检测，
 * 以及装配顺序的稳定性。
 */
class CapabilityRegistryTest {

    @Test
    void shouldRejectDuplicateCapabilityIdAndKeepOriginalIntact() {
        DefaultCapabilityRegistry registry = newRegistry();
        RecordingCapability original = new RecordingCapability("memory.shortterm");
        registry.register(original);

        assertThatThrownBy(() -> registry.register(new RecordingCapability("memory.shortterm")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("memory.shortterm");

        CapabilityAssembly assembly = assemble(registry, spec("memory.shortterm"));

        assertThat(assembly.capabilities()).containsExactly(original);
    }

    @Test
    void shouldRejectCapabilityIdOutsideContractTable() {
        DefaultCapabilityRegistry registry = newRegistry();

        assertThatThrownBy(() -> registry.register(new RecordingCapability("fake.a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fake.a");
    }

    @Test
    void shouldThrowWhenDeclaredCapabilityIsNotRegistered() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("memory.shortterm"));

        AgentSpec spec = spec("memory.shortterm", "rag.generic");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityNotRegisteredException.class)
                .hasMessageContaining("rag.generic");
    }

    /**
     * 声明了「契约内但尚无实现」的能力标识时，错误必须**可定位**。
     *
     * <p>{@code rag.ontology} 在契约全表内（14 项，plan 锁定），
     * 但本仓库尚未提供它的能力实现（语义检索属 tasks.md 7.8）。
     *
     * <p>因此声明它时：<b>不能</b>被 spec 校验拒标识（它是合法契约标识），
     * <b>不能</b>被静默忽略，而应抛
     * {@link CapabilityNotRegisteredException} 且消息明确指出
     * 「该标识在契约全表内但尚无实现」—— 与「拼写错误」可区分。
     */
    @Test
    void shouldGiveALocatableErrorForAContractCapabilityWithoutImplementation() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("memory.shortterm"));

        AgentSpec spec = spec("memory.shortterm", "rag.ontology");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityNotRegisteredException.class)
                .hasMessageContaining("rag.ontology")
                .hasMessageContaining("契约全表内")
                .hasMessageContaining("尚未提供能力实现");
    }

    /**
     * 契约**外**的标识必须给出「拼写有误」的提示 —— 与上一条可区分。
     */
    @Test
    void shouldHintAtATypoForACapabilityOutsideTheContractTable() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("memory.shortterm"));

        AgentSpec spec = spec("memory.shortterm", "rag.ontolgy");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityNotRegisteredException.class)
                .hasMessageContaining("rag.ontolgy")
                .hasMessageContaining("拼写");
    }

    @Test
    void shouldThrowCapabilityMissingWhenDeclaredDependencyIsNotDeclared() {
        DefaultCapabilityRegistry registry = newRegistry();
        // rag.generic 依赖 memory.longterm，但定义只声明了 rag.generic
        registry.register(new RecordingCapability("rag.generic", Set.of("memory.longterm"), Set.of()));
        registry.register(new RecordingCapability("memory.longterm"));

        AgentSpec spec = spec("rag.generic");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityMissingException.class)
                .hasMessageContaining("memory.longterm");
    }

    @Test
    void shouldThrowCapabilityConflictWithBothIdsInMessage() {
        DefaultCapabilityRegistry registry = newRegistry();
        // 双向声明互斥
        registry.register(new RecordingCapability("rag.generic", Set.of(), Set.of("rag.ontology")));
        registry.register(new RecordingCapability("rag.ontology", Set.of(), Set.of("rag.generic")));

        AgentSpec spec = spec("rag.generic", "rag.ontology");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityConflictException.class)
                .hasMessageContaining("rag.generic")
                .hasMessageContaining("rag.ontology");
    }

    @Test
    void shouldDetectConflictSymmetrically() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("rag.generic"));
        // 只单向声明互斥：rag.ontology 声明与 rag.generic 互斥
        registry.register(new RecordingCapability("rag.ontology", Set.of(), Set.of("rag.generic")));

        AgentSpec spec = spec("rag.generic", "rag.ontology");

        assertThatThrownBy(() -> registry.assemble(spec, TestContexts.root(spec)))
                .isInstanceOf(CapabilityConflictException.class)
                .hasMessageContaining("rag.generic")
                .hasMessageContaining("rag.ontology");
    }

    @Test
    void shouldOrderDependenciesBeforeDependents() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("rag.generic", Set.of("memory.longterm"), Set.of()));
        registry.register(new RecordingCapability("memory.longterm"));

        AgentSpec spec = spec("rag.generic", "memory.longterm");
        CapabilityAssembly assembly = assemble(registry, spec);

        assertThat(capabilityIdsOf(assembly)).containsExactly("memory.longterm", "rag.generic");
    }

    @Test
    void shouldKeepFragmentsContributedThroughChildContext() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new ChildContributingCapability("skills"));

        AgentSpec spec = spec("skills");
        CapabilityAssembly assembly = assemble(registry, spec);

        // 子上下文与父上下文共享片段收集域 —— 子上下文贡献的片段不得丢失
        // （注册表独占装配域，BASE 片段同样在该域内，故一并出现在结果中）
        assertThat(assembly.promptFragments())
                .extracting(PromptFragment::content)
                .containsExactly("基础提示词", "子上下文片段");
    }

    @Test
    void shouldExposeCapabilityIdOnChildContext() {
        DefaultCapabilityRegistry registry = newRegistry();
        ChildContributingCapability capability = new ChildContributingCapability("skills");
        registry.register(capability);

        AgentSpec spec = spec("skills");
        assemble(registry, spec);

        // 装配域派生的子上下文携带自身的能力标识
        assertThat(capability.observedCapabilityId()).isEqualTo("skills");
    }

    @Test
    void shouldSortIndependentsByRegistrationOrderStably() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("memory.shortterm"));
        registry.register(new RecordingCapability("skills"));
        registry.register(new RecordingCapability("tracing"));

        AgentSpec spec = spec("tracing", "memory.shortterm", "skills");
        CapabilityAssembly assembly = assemble(registry, spec);

        assertThat(capabilityIdsOf(assembly))
                .containsExactly("memory.shortterm", "skills", "tracing");
    }

    @Test
    void shouldProduceSameOrderOnRepeatedAssembly() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("rag.generic", Set.of("memory.longterm"), Set.of()));
        registry.register(new RecordingCapability("memory.longterm"));
        registry.register(new RecordingCapability("skills"));

        AgentSpec spec = spec("skills", "rag.generic", "memory.longterm");

        assertThat(capabilityIdsOf(assemble(registry, spec)))
                .isEqualTo(capabilityIdsOf(assemble(registry, spec)));
    }

    @Test
    void topologicalSorterShouldBeStableAcrossRepeatedSorts() {
        List<String> ids = List.of("c", "a", "b");
        Map<String, Set<String>> requires = new LinkedHashMap<>();
        requires.put("a", Set.of("b"));
        requires.put("b", Set.of());
        requires.put("c", Set.of());

        List<String> first = TopologicalSorter.sort(ids, requires::get, List.of("c", "a", "b"));
        List<String> second = TopologicalSorter.sort(ids, requires::get, List.of("c", "a", "b"));

        assertThat(first).isEqualTo(second);
        // c 无依赖且注册序最前 → 最先装配；b 须先于依赖它的 a
        assertThat(first).containsExactly("c", "b", "a");
    }

    @Test
    void topologicalSorterShouldRejectCyclicDependencies() {
        Map<String, Set<String>> requires = new LinkedHashMap<>();
        requires.put("a", Set.of("b"));
        requires.put("b", Set.of("a"));

        assertThatThrownBy(() -> TopologicalSorter.sort(List.of("a", "b"), requires::get, List.of("a", "b")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldIncludeBasePromptFragmentWhenAssembledDirectlyThroughRegistry() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("skills"));

        AgentSpec spec = spec("skills");
        CapabilityAssembly assembly = registry.assemble(spec, TestContexts.root(spec));

        // 直接调用注册表 —— BASE 片段同样必须在片段集合里
        // （注册表独占装配域并自行注入 BASE，与经 AgentAssembler 装配的路径等价）
        assertThat(assembly.promptFragments())
                .extracting(PromptFragment::content)
                .containsExactly("基础提示词", "技能-skills");
    }

    @Test
    void shouldWriteNameAndModelIntoBuilderBeforeCapabilitiesAreApplied() {
        DefaultCapabilityRegistry registry = newRegistry();
        RecordingCapability capability = new RecordingCapability("skills");
        registry.register(capability);

        AgentSpec spec = spec("skills");
        CapabilityAssembly assembly = registry.assemble(spec, TestContexts.root(spec));

        // 能力在 apply 时就能看到最终生效的名称与模型。
        //
        // 模型标识带厂商前缀 —— 框架按 "<厂商>:.+" 匹配厂商提供方，
        // 不带前缀匹配不到任何提供方，装配期会失败。
        assertThat(capability.observedName()).isEqualTo("agent");
        assertThat(capability.observedModel()).isEqualTo("openai:gpt-4o");
        assertThat(((RecordingBuilder) assembly.builder()).name()).isEqualTo("agent");
        assertThat(((RecordingBuilder) assembly.builder()).model()).isEqualTo("openai:gpt-4o");
    }

    @Test
    void shouldKeepExplicitModelPrefixInsteadOfConcatenatingProvider() {
        // 用户显式写的前缀优先 —— 否则「声明的厂商」与「实际用的厂商」会静默不一致。
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("skills"));

        AgentSpec spec = specWithModel(new ModelSpec("openai", "dashscope:qwen-max", Map.of()), "skills");
        CapabilityAssembly assembly = registry.assemble(spec, TestContexts.root(spec));

        assertThat(((RecordingBuilder) assembly.builder()).model())
                .as("已带前缀的标识必须原样使用，不重复拼接")
                .isEqualTo("dashscope:qwen-max");
    }

    @Test
    void shouldLeaveModelIdUnchangedWhenProviderIsBlank() {
        // 两个来源都没有可用前缀时原样使用，交由框架报错 ——
        // 平台不猜厂商。
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("skills"));

        AgentSpec spec = specWithModel(new ModelSpec("", "gpt-4o", Map.of()), "skills");
        CapabilityAssembly assembly = registry.assemble(spec, TestContexts.root(spec));

        assertThat(((RecordingBuilder) assembly.builder()).model())
                .as("provider 为空时不得凭空拼出厂商前缀")
                .isEqualTo("gpt-4o");
    }

    @Test
    void shouldSkipWritingNullIdentityIntoBuilder() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new RecordingCapability("skills"));

        AgentSpec spec = spec("skills");
        // 元数据为 null —— 不应把 null 透传给构建器
        AgentSpec specWithoutMetadata = new AgentSpec(
                "v1",
                "Agent",
                null,
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "基础提示词",
                spec.capabilities(),
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());

        CapabilityAssembly assembly = registry.assemble(specWithoutMetadata, TestContexts.root(specWithoutMetadata));

        assertThat(((RecordingBuilder) assembly.builder()).name()).isNull();
    }

    @Test
    void shouldRejectChildContextWithBlankCapabilityId() {
        AgentSpec spec = spec("skills");
        AssemblyFragments domain = new AssemblyFragments(TestContexts.root(spec), spec);

        assertThatThrownBy(() -> domain.child(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("能力标识");
        assertThatThrownBy(() -> domain.child("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("能力标识");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一个使用<b>纯 SPI 测试替身</b>构建器的注册表。
     *
     * <p>刻意不依赖 adapter —— 注册表与 adapter 的具体实现已解绑，
     * 它只依赖 {@code Supplier<AgentBuilder>}。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry newRegistry() {
        return new DefaultCapabilityRegistry(RecordingBuilder::new);
    }

    /**
     * 执行一次装配。
     *
     * @param registry 注册表
     * @param spec 定义
     * @return 装配结果
     */
    private static CapabilityAssembly assemble(DefaultCapabilityRegistry registry, AgentSpec spec) {
        return registry.assemble(spec, TestContexts.root(spec));
    }

    /**
     * 提取装配结果中的能力标识。
     *
     * @param assembly 装配结果
     * @return 能力标识列表
     */
    private static List<String> capabilityIdsOf(CapabilityAssembly assembly) {
        List<String> ids = new ArrayList<>();
        for (AgentCapability capability : assembly.capabilities()) {
            ids.add(capability.id());
        }
        return ids;
    }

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
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造一份带指定模型声明的智能体定义 —— 用于验证模型标识的厂商前缀补全规则。
     *
     * @param model 模型声明
     * @param capabilityIds 能力标识列表
     * @return 智能体定义
     */
    private static AgentSpec specWithModel(ModelSpec model, String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String id : capabilityIds) {
            capabilities.add(new CapabilitySpec(id, Map.of()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                model,
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 记录被调用情况的能力实现，用于断言装配顺序与幂等性。
     */
    static final class RecordingCapability implements AgentCapability {

        /** 能力标识。 */
        private final String id;

        /** 依赖的能力标识集合。 */
        private final Set<String> requires;

        /** 互斥的能力标识集合。 */
        private final Set<String> conflictsWith;

        /** 装配时被调用的上下文记录。 */
        private final List<CapabilityContext> appliedContexts = new ArrayList<>();

        /** 装配时观察到的构建器名称。 */
        private String observedName;

        /** 装配时观察到的模型标识。 */
        private String observedModel;

        RecordingCapability(String id) {
            this(id, Set.of(), Set.of());
        }

        RecordingCapability(String id, Set<String> requires, Set<String> conflictsWith) {
            this.id = id;
            this.requires = requires;
            this.conflictsWith = conflictsWith;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Set<String> requires() {
            return requires;
        }

        @Override
        public Set<String> conflictsWith() {
            return conflictsWith;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 测试替身不做配置校验
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            appliedContexts.add(context);
            context.contributePrompt(PromptPriority.SKILL, "技能-" + id);
            builder.tool(id, new MapConfig(Map.of("capability", id)));
            if (builder instanceof RecordingBuilder recording) {
                observedName = recording.name();
                observedModel = recording.model();
            }
        }

        /**
         * 返回装配时能力观察到的构建器名称。
         *
         * @return 观察到的名称
         */
        String observedName() {
            return observedName;
        }

        /**
         * 返回装配时能力观察到的模型标识。
         *
         * @return 观察到的模型标识
         */
        String observedModel() {
            return observedModel;
        }

        /** 返回被装配时使用的上下文。 */
        List<CapabilityContext> appliedContexts() {
            return appliedContexts;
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

    /**
     * 纯 SPI 的构建器替身 —— 证明注册表与 adapter 的具体实现已解绑。
     *
     * <p>它只实现 spi 的 {@link AgentBuilder}，不引用任何 adapter 或框架类型。
     */
    static final class RecordingBuilder implements AgentBuilder {

        /** 已设置的名称。 */
        private String name;

        /** 已设置的系统提示词。 */
        private String sysPrompt;

        /** 已设置的模型标识。 */
        private String model;

        /** 已声明的工具标识，按声明顺序。 */
        private final List<String> toolIds = new ArrayList<>();

        @Override
        public AgentBuilder name(String name) {
            this.name = name;
            return this;
        }

        @Override
        public AgentBuilder sysPrompt(String sysPrompt) {
            this.sysPrompt = sysPrompt;
            return this;
        }

        @Override
        public AgentBuilder model(String model) {
            this.model = model;
            return this;
        }

        @Override
        public AgentBuilder tool(String toolId, CapabilityConfig config) {
            toolIds.add(toolId);
            return this;
        }

        /** 返回已设置的名称。 */
        String name() {
            return name;
        }

        /** 返回已设置的系统提示词。 */
        String sysPrompt() {
            return sysPrompt;
        }

        /** 返回已设置的模型标识。 */
        String model() {
            return model;
        }

        /** 返回已声明的工具标识。 */
        List<String> toolIds() {
            return List.copyOf(toolIds);
        }
    }

    /**
     * 经<b>子上下文</b>贡献片段的能力 —— 用于验证子上下文共享父上下文的片段收集域。
     */
    static final class ChildContributingCapability implements AgentCapability {

        /** 能力标识。 */
        private final String id;

        /** 装配时观察到的子上下文能力标识。 */
        private String observedCapabilityId;

        ChildContributingCapability(String id) {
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
            observedCapabilityId = context.capabilityId();
            CapabilityContext child = context.child(context.capabilityId());
            child.contributePrompt(PromptPriority.SKILL, "子上下文片段");
        }

        /** 返回装配时观察到的子上下文能力标识。 */
        String observedCapabilityId() {
            return observedCapabilityId;
        }
    }
}
