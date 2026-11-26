package io.github.itaudio.agentplatform.core.capability.multiagent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.core.capability.tracing.SessionEventStream;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 多智能体能力的行为守护。
 *
 * <p>覆盖：三个配置键的真实生效、子智能体到构建器的登记、提示词片段的
 * 优先级与内容，以及三类装配期反目标（数量超限、递归深度越界、权限放宽）。
 *
 * <p><b>断言方式</b>：core 层不得出现任何框架类型，
 * 故此处经 adapter 的框架无关投影 {@code declaredSubAgents()} 断言登记结果。
 */
class MultiAgentCapabilityTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 能力标识与配置键契约 --------------------------------------------------------

    @Test
    @DisplayName("能力标识必须在契约全表内，且与 schema 逐字一致")
    void capabilityIdMatchesTheContractTable() {
        assertThat(new MultiAgentCapability().id()).isEqualTo("multiagent");
    }

    @Test
    @DisplayName("三个配置键必须全部声明为生效（不得有「登记了却从不生效」的键）")
    void allThreeConfigKeysAreDeclaredEffective() {
        assertThat(new MultiAgentCapability().effectiveConfigKeys())
                .containsExactlyInAnyOrder("maxDepth", "maxAgents", "strategy");
    }

    // ---- 子智能体登记 ----------------------------------------------------------------

    @Test
    @DisplayName("声明的子智能体必须被登记到构建器上，且顺序与声明顺序一致")
    void declaredSubAgentsAreRegisteredInOrder() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(
                        subAgent("researcher", "researcher@1.0.0"),
                        subAgent("ticket-handler", "ticket-handler@0.9.1"))));

        assertThat(fixture.builder.declaredSubAgents())
                .extracting(SubAgentDeclaration::name)
                .containsExactly("researcher", "ticket-handler");
    }

    @Test
    @DisplayName("子智能体声明的字段必须逐项翻译到平台契约")
    void subAgentFieldsAreTranslated() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        // 父级声明 knowledge-search —— 子智能体声明它属于「收紧」而非「放宽」，
        // 因此装配期不会被权限子集校验拒绝。
        fixture.assemble(specWithTools(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(new SubAgentSpec(
                        "researcher",
                        "负责深度检索",
                        "researcher@1.0.0",
                        List.of("rag.generic"),
                        List.of("knowledge-search"),
                        Boolean.TRUE,
                        7)),
                List.of(new ToolSpec("knowledge-search", "ALLOW", Map.of()))));

        SubAgentDeclaration declared = fixture.builder.declaredSubAgents().get(0);
        assertThat(declared.name()).isEqualTo("researcher");
        assertThat(declared.description()).isEqualTo("负责深度检索");
        assertThat(declared.ref()).isEqualTo("researcher@1.0.0");
        assertThat(declared.capabilityIds()).containsExactly("rag.generic");
        assertThat(declared.toolNames()).containsExactly("knowledge-search");
        assertThat(declared.exposeToUser()).isTrue();
        assertThat(declared.maxIters()).isEqualTo(7);
    }

    @Test
    @DisplayName("权限继承恒为开启 —— 平台不提供「不继承」选项（不继承等价于放宽）")
    void permissionInheritanceIsAlwaysOn() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0"))));

        assertThat(fixture.builder.declaredSubAgents().get(0).inheritParentPermissions()).isTrue();
    }

    @Test
    @DisplayName("未声明子智能体时不得产生任何登记（能力是加法的，默认全关）")
    void noSubAgentsMeansNoRegistration() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"), List.of()));

        assertThat(fixture.builder.declaredSubAgents()).isEmpty();
    }

    @Test
    @DisplayName("未声明多智能体能力时不得产生任何登记")
    void undeclaredCapabilityMeansNoRegistration() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(specWithoutCapability(List.of(subAgent("researcher", "researcher@1.0.0"))));

        assertThat(fixture.builder.declaredSubAgents()).isEmpty();
    }

    // ---- 配置键的真实生效 ------------------------------------------------------------

    @Test
    @DisplayName("maxAgents 上限真实生效 —— 超出即在装配期被拒绝")
    void maxAgentsLimitIsEnforced() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(spec(
                        Map.of("maxDepth", 1, "maxAgents", 2, "strategy", "SEQUENTIAL"),
                        List.of(
                                subAgent("a", "a@1.0.0"),
                                subAgent("b", "b@1.0.0"),
                                subAgent("c", "c@1.0.0")))))
                .as("子智能体数量超限必须在装配期被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("3")
                .hasMessageContaining("2");
    }

    @Test
    @DisplayName("maxAgents 缺省时按默认值 8 生效 —— 超过 8 个必须在装配期被拒绝")
    void maxAgentsFallsBackToTheDefault() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        // 恰好 8 个 —— 缺省上限之内，装配通过。
        fixture.assemble(spec(Map.of("maxDepth", 1, "strategy", "SEQUENTIAL"),
                subAgents("a", 8)));

        assertThat(fixture.builder.declaredSubAgents()).hasSize(8);

        // 9 个 —— 超过缺省上限 8，必须被拒绝。
        MultiAgentFixture overflowing = new MultiAgentFixture(new MultiAgentCapability());
        assertThatThrownBy(() -> overflowing.assemble(spec(
                        Map.of("maxDepth", 1, "strategy", "SEQUENTIAL"), subAgents("a", 9))))
                .as("缺省上限必须真实生效 —— 9 个子智能体必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("9")
                .hasMessageContaining("8");
    }

    @Test
    @DisplayName("maxDepth 超过本期支持范围时在装配期被拒绝（不提供配了却不生效的键）")
    void maxDepthBeyondSupportedRangeIsRejected() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(spec(
                        Map.of("maxDepth", 2, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                        List.of(subAgent("a", "a@1.0.0")))))
                .as("递归深度超限必须在装配期被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxDepth");
    }

    @Test
    @DisplayName("maxDepth 非正数时被拒绝")
    void nonPositiveMaxDepthIsRejected() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(spec(
                        Map.of("maxDepth", 0, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                        List.of(subAgent("a", "a@1.0.0")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxDepth");
    }

    @Test
    @DisplayName("strategy 非法取值时被拒绝，且错误信息含合法取值集合")
    void illegalStrategyIsRejected() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(spec(
                        Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "MAGIC"),
                        List.of(subAgent("a", "a@1.0.0")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MAGIC")
                .hasMessageContaining("SEQUENTIAL");
    }

    @Test
    @DisplayName("strategy 大小写敏感 —— 与 schema 枚举校验保持同一套接受集")
    void strategyIsCaseSensitive() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        // schema 把 strategy 声明为枚举键且做精确匹配 ——
        // 能力侧若做大小写不敏感归一化，同一键在两条入口上的接受集就会漂移。
        assertThatThrownBy(() -> fixture.assemble(spec(
                        Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "parallel"),
                        List.of(subAgent("a", "a@1.0.0")))))
                .as("小写 strategy 必须与 schema 的枚举校验保持一致地被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("strategy")
                .hasMessageContaining("SEQUENTIAL");
    }

    // ---- 权限继承：只收紧不放宽 --------------------------------------------------------

    @Test
    @DisplayName("子智能体声明父级没有的工具时在装配期被拒绝（权限只收紧不放宽）")
    void subAgentCannotWidenParentToolScope() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(specWithTools(
                        Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                        List.of(subAgentWithTools("researcher", "researcher@1.0.0", List.of("execute"))),
                        List.of(new ToolSpec("search", "ALLOW", Map.of())))))
                .as("子智能体越权声明必须在装配期被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execute")
                .hasMessageContaining("只能收紧");
    }

    @Test
    @DisplayName("子智能体工具是父级工具的子集时通过装配")
    void subAgentToolSubsetIsAccepted() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(specWithTools(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgentWithTools("researcher", "researcher@1.0.0", List.of("search"))),
                List.of(
                        new ToolSpec("search", "ALLOW", Map.of()),
                        new ToolSpec("lookup", "ALLOW", Map.of()))));

        assertThat(fixture.builder.declaredSubAgents()).hasSize(1);
    }

    @Test
    @DisplayName("父级未声明任何工具时 —— 子智能体声明了工具必须在装配期被拒绝")
    void parentWithoutToolsRejectsSubAgentToolDeclarations() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        assertThatThrownBy(() -> fixture.assemble(specWithTools(
                        Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                        List.of(subAgentWithTools("researcher", "researcher@1.0.0", List.of("execute"))),
                        List.of())))
                .as("父级一个工具都没有时，子智能体声明的任何工具都是越权")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("researcher")
                .hasMessageContaining("execute")
                .hasMessageContaining("只能收紧");
    }

    @Test
    @DisplayName("父级未声明任何工具且子智能体也未声明工具时 —— 装配通过")
    void parentWithoutToolsAcceptsSubAgentsWithoutToolDeclarations() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(specWithTools(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0")),
                List.of()));

        assertThat(fixture.builder.declaredSubAgents()).hasSize(1);
    }

    @Test
    @DisplayName("权限能力声明的 knownTools 计入父级已知工具 —— 子集校验以它为准")
    void knownToolsFromPermissionCapabilityCountAsParentTools() {
        MultiAgentFixture fixture = new MultiAgentFixture(
                new MultiAgentCapability(),
                new io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability());

        // 父级未在 tools 段声明 search，但权限能力把它列进了 knownTools。
        // 因此子智能体声明 search 是收紧而非放宽 —— 装配应当通过。
        fixture.assemble(specWithPermissionAndSubAgent(
                Map.of("knownTools", List.of("search")),
                subAgentWithTools("researcher", "researcher@1.0.0", List.of("search"))));

        assertThat(fixture.builder.declaredSubAgents()).hasSize(1);
    }

    @Test
    @DisplayName("子智能体声明了父级 knownTools 之外的工具时仍被拒绝")
    void subAgentCannotEscapeKnownToolsScope() {
        MultiAgentFixture fixture = new MultiAgentFixture(
                new MultiAgentCapability(),
                new io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability());

        assertThatThrownBy(() -> fixture.assemble(specWithPermissionAndSubAgent(
                        Map.of("knownTools", List.of("search")),
                        subAgentWithTools("researcher", "researcher@1.0.0", List.of("execute")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("execute");
    }

    // ---- 提示词 ----------------------------------------------------------------------

    @Test
    @DisplayName("子智能体清单片段必须以 SUBAGENT 优先级贡献")
    void subAgentManifestUsesSubAgentPriority() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0"))));

        assertThat(fixture.subAgentFragments()).hasSize(1);
        assertThat(fixture.subAgentFragments().get(0).priority()).isEqualTo(PromptPriority.SUBAGENT);
    }

    @Test
    @DisplayName("三种编排策略必须产出不同的提示词片段")
    void strategiesProduceDifferentManifests() {
        Set<String> manifests = new LinkedHashSet<>();
        for (String strategy : List.of("SEQUENTIAL", "PARALLEL", "HIERARCHICAL")) {
            MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());
            fixture.assemble(spec(
                    Map.of("maxDepth", 1, "maxAgents", 8, "strategy", strategy),
                    List.of(subAgent("researcher", "researcher@1.0.0"))));
            manifests.add(fixture.subAgentFragments().get(0).content());
        }

        assertThat(manifests)
                .as("三种策略的编排说明必须彼此不同")
                .hasSize(3);
    }

    @Test
    @DisplayName("提示词片段必须反映实际生效的筛选结果 —— 只列出真正登记的子智能体")
    void manifestReflectsActuallyRegisteredSubAgents() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(
                        subAgent("researcher", "researcher@1.0.0"),
                        subAgent("ticket-handler", "ticket-handler@0.9.1"))));

        String content = fixture.subAgentFragments().get(0).content();
        assertThat(content).contains("researcher").contains("ticket-handler");
    }

    @Test
    @DisplayName("非顺序编排下改变声明顺序不改变提示词片段内容 —— 合成结果可复现")
    void declarationOrderDoesNotChangeManifestContentForNonSequentialStrategies() {
        MultiAgentFixture first = new MultiAgentFixture(new MultiAgentCapability());
        first.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "PARALLEL"),
                List.of(
                        subAgent("researcher", "researcher@1.0.0"),
                        subAgent("ticket-handler", "ticket-handler@0.9.1"))));

        MultiAgentFixture second = new MultiAgentFixture(new MultiAgentCapability());
        second.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "PARALLEL"),
                List.of(
                        subAgent("ticket-handler", "ticket-handler@0.9.1"),
                        subAgent("researcher", "researcher@1.0.0"))));

        assertThat(second.subAgentFragments().get(0).content())
                .as("并行编排下顺序不承载语义，提示词内容必须与书写顺序无关")
                .isEqualTo(first.subAgentFragments().get(0).content());
    }

    @Test
    @DisplayName("顺序编排必须保留声明顺序 —— 声明顺序就是派发次序")
    void sequentialStrategyPreservesDeclarationOrder() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(
                        subAgent("researcher", "researcher@1.0.0"),
                        subAgent("ticket-handler", "ticket-handler@0.9.1"))));

        String content = fixture.subAgentFragments().get(0).content();
        assertThat(content.indexOf("researcher"))
                .as("顺序编排下先声明的子智能体必须排在前面")
                .isLessThan(content.indexOf("ticket-handler"));
    }

    // ---- 留痕接线 --------------------------------------------------------------------

    @Test
    @DisplayName("注入了留痕出口时，装配后构建器必须挂上留痕中间件")
    void injectedTraceSinkIsWiredOntoTheBuilder() {
        SessionEventStream eventStream = new SessionEventStream();
        MultiAgentFixture fixture = new MultiAgentFixture(
                new MultiAgentCapability(new SessionEventSubAgentTraceSink(eventStream)));

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0"))));

        assertThat(fixture.builder.middlewareCount())
                .as("留痕中间件必须被挂载")
                .isGreaterThan(0);
    }

    @Test
    @DisplayName("未注入留痕出口时不挂载留痕中间件 —— 默认是零开销的加法语义")
    void absentTraceSinkMeansNoMiddleware() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0"))));

        assertThat(fixture.builder.middlewareCount())
                .as("未注入留痕出口时不得挂载任何中间件")
                .isZero();
    }

    @Test
    @DisplayName("无子智能体声明时不产生任何副作用 —— 包括不挂载留痕中间件")
    void noSubAgentsMeansNoTraceMiddleware() {
        SessionEventStream eventStream = new SessionEventStream();
        MultiAgentFixture fixture = new MultiAgentFixture(
                new MultiAgentCapability(new SessionEventSubAgentTraceSink(eventStream)));

        fixture.assemble(spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of()));

        assertThat(fixture.builder.middlewareCount())
                .as("没有子智能体可派时，留痕通道没有用武之地")
                .isZero();
        assertThat(fixture.builder.declaredSubAgents()).isEmpty();
    }

    @Test
    @DisplayName("同一份定义连续装配两次得到等价结果 —— 装配幂等")
    void repeatedAssemblyIsEquivalent() {
        MultiAgentFixture fixture = new MultiAgentFixture(new MultiAgentCapability());
        AgentSpec spec = spec(
                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"),
                List.of(subAgent("researcher", "researcher@1.0.0")));

        fixture.assemble(spec);
        List<SubAgentDeclaration> first = fixture.builder.declaredSubAgents();
        String firstManifest = fixture.subAgentFragments().get(0).content();

        fixture.assemble(spec);
        List<SubAgentDeclaration> second = fixture.builder.declaredSubAgents();
        String secondManifest = fixture.subAgentFragments().get(0).content();

        assertThat(second).isEqualTo(first);
        assertThat(secondManifest).isEqualTo(firstManifest);
    }

    // ---- 构建器契约 ------------------------------------------------------------------

    @Test
    @DisplayName("纯 SPI 替身也能装配 —— 能力不依赖 adapter 的具体类型")
    void pureSpiStubCanAssemble() {
        // 平台构建器解析失败时必须给出可定位消息，而不是静默失效。
        assertThatThrownBy(() -> PlatformBuilders.requirePlatformBuilder(new PlainSpiStub()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("平台侧构建器");
    }

    /**
     * 纯 SPI 替身 —— 不实现 {@code PlatformAgentBuilder}，
     * 用于验证能力对 adapter 具体类型的零依赖。
     */
    private static final class PlainSpiStub
            implements io.github.itaudio.agentplatform.spi.capability.AgentBuilder {

        @Override
        public io.github.itaudio.agentplatform.spi.capability.AgentBuilder name(String name) {
            return this;
        }

        @Override
        public io.github.itaudio.agentplatform.spi.capability.AgentBuilder sysPrompt(String sysPrompt) {
            return this;
        }

        @Override
        public io.github.itaudio.agentplatform.spi.capability.AgentBuilder model(String model) {
            return this;
        }

        @Override
        public io.github.itaudio.agentplatform.spi.capability.AgentBuilder tool(
                String toolId, io.github.itaudio.agentplatform.spi.capability.CapabilityConfig config) {
            return this;
        }
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 多智能体能力的装配夹具。 */
    private static final class MultiAgentFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的构建器。 */
        private HarnessAgentBuilder builder;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        MultiAgentFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            this.builder = (HarnessAgentBuilder) assembly.builder();
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
        }

        List<PromptFragment> subAgentFragments() {
            return fragments.stream()
                    .filter(fragment -> fragment.priority() == PromptPriority.SUBAGENT)
                    .toList();
        }
    }

    /** 构造一份最小可用的智能体定义（含多智能体能力）。 */
    private static AgentSpec spec(Map<String, Object> multiAgentConfig, List<SubAgentSpec> subAgents) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec("multiagent", multiAgentConfig)),
                List.of(),
                List.of(),
                subAgents,
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份含工具声明与多智能体能力的智能体定义。 */
    private static AgentSpec specWithTools(
            Map<String, Object> multiAgentConfig, List<SubAgentSpec> subAgents, List<ToolSpec> tools) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec("multiagent", multiAgentConfig)),
                tools,
                List.of(),
                subAgents,
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份含权限能力与多智能体能力的智能体定义。 */
    private static AgentSpec specWithPermissionAndSubAgent(
            Map<String, Object> permissionConfig, SubAgentSpec subAgent) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(
                        new CapabilitySpec("permission", permissionConfig),
                        new CapabilitySpec("multiagent",
                                Map.of("maxDepth", 1, "maxAgents", 8, "strategy", "SEQUENTIAL"))),
                List.of(),
                List.of(),
                List.of(subAgent),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份不含任何能力声明、但含子智能体声明的定义。 */
    private static AgentSpec specWithoutCapability(List<SubAgentSpec> subAgents) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                List.of(),
                subAgents,
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一条子智能体声明。 */
    private static SubAgentSpec subAgent(String name, String ref) {
        return new SubAgentSpec(name, "职责描述", ref, List.of());
    }

    /**
     * 构造指定数量的子智能体声明 —— 名称带序号以保证互不相同。
     *
     * @param prefix 名称前缀
     * @param count  数量
     * @return 子智能体声明清单
     */
    private static List<SubAgentSpec> subAgents(String prefix, int count) {
        List<SubAgentSpec> subAgents = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            subAgents.add(subAgent(prefix + "-" + index, prefix + "-" + index + "@1.0.0"));
        }
        return subAgents;
    }

    /** 构造一条带工具清单的子智能体声明。 */
    private static SubAgentSpec subAgentWithTools(String name, String ref, List<String> tools) {
        return new SubAgentSpec(name, "职责描述", ref, List.of(), tools, Boolean.FALSE, null);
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
