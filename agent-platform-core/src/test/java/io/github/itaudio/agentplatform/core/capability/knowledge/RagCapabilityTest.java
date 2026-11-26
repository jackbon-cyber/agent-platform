package io.github.itaudio.agentplatform.core.capability.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.adapter.knowledge.local.LocalLexicalKnowledgeProvider;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.core.prompt.PromptComposer;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 知识检索能力的<b>被测对象</b>行为守护（5.4–5.7）。
 *
 * <p><b>关键约束（Task 4 的教训）</b>：断言一律经<b>能力自身</b>的入口
 * （{@link RagCapability#ingest} / {@link RagCapability#retrieve} /
 * {@link RagCapability#inject}），
 * <b>不</b>绕到 {@link KnowledgeProvider} 实现去测 —— 否则测的是邻居，不是能力。
 *
 * <p><b>反证测试</b>：能力未注册时，其提示词贡献不存在。
 */
class RagCapabilityTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 5.4 后端抽象与切换 ------------------------------------------------------------

    @Test
    @DisplayName("5.4 切换后端时同一份智能体定义无需修改")
    void switchingBackendKeepsTheSameAgentDefinition() {
        AgentSpec spec = spec("rag.generic", Map.of("topK", 5, "injectLimit", 2));

        RagCapability first = new RagCapability(new LocalLexicalKnowledgeProvider());
        RagCapability second = new RagCapability(new LocalLexicalKnowledgeProvider());

        KnowledgeFixture firstFixture = new KnowledgeFixture(first);
        KnowledgeFixture secondFixture = new KnowledgeFixture(second);
        firstFixture.assemble(spec);
        secondFixture.assemble(spec);

        assertThat(firstFixture.assembledSpec())
                .as("两份装配用的是同一份定义 —— 换后端不改定义")
                .isEqualTo(secondFixture.assembledSpec());
        assertThat(firstFixture.assembledSpec().capabilities().get(0).config())
                .as("定义中不含任何后端标识 —— 后端由部署配置决定")
                .doesNotContainKeys("backend", "docker", "http");
    }

    @Test
    @DisplayName("5.4 后端不可用时在装配期报错，而非静默回退")
    void unavailableBackendFailsAtAssemblyTime() {
        RagCapability capability = new RagCapability(new UnavailableProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec("rag.generic", Map.of())))
                .as("后端不可用必须在装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用");
    }

    @Test
    @DisplayName("5.4 装配失败后不留半装配状态 —— 能力回到未装配态")
    void assemblyFailureLeavesNoResidualState() {
        RagCapability capability = new RagCapability(new UnavailableProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec("rag.generic", Map.of())))
                .isInstanceOf(IllegalStateException.class);

        assertThat(capability.assembled())
                .as("装配失败后不得残留已装配状态")
                .isFalse();
        assertThatThrownBy(() -> capability.retrieve("kb", "查询"))
                .as("装配失败后不得保留可用的检索入口")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("5.4 后端注册表在找不到后端时报错并指明不可用，不静默回退")
    void providerRegistryFailsWhenBackendIsAbsent() {
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider());

        assertThat(registry.resolve(LocalLexicalKnowledgeProvider.BACKEND_ID)).isNotNull();
        assertThatThrownBy(() -> registry.resolve("no-such-backend"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用");
        assertThat(registry.find("no-such-backend")).isEmpty();
    }

    // ---- 5.5 检索契约 ----------------------------------------------------------------

    @Test
    @DisplayName("5.5 检索返回的文档均属该知识库，且条数上限生效")
    void retrieveIsScopedToKnowledgeBaseAndRespectsTopK() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of("topK", 2)));

        capability.ingest("kb-alpha", document("src-1", "Alpha 文档 内容"));
        capability.ingest("kb-alpha", document("src-2", "Alpha 文档 内容二"));
        capability.ingest("kb-alpha", document("src-3", "Alpha 文档 内容三"));
        capability.ingest("kb-beta", document("src-4", "Beta 文档 内容"));

        List<KnowledgeDocument> hits = capability.retrieve("kb-alpha", "文档");

        assertThat(hits)
                .as("只返回该知识库的文档，且不超过 topK")
                .hasSize(2);
        assertThat(hits).allSatisfy(document ->
                assertThat(document.knowledgeId()).isEqualTo("kb-alpha"));
        assertThat(hits).extracting(KnowledgeDocument::sourceId)
                .doesNotContain("src-4");
    }

    @Test
    @DisplayName("5.5 来源标识可回溯 —— 经能力入口入库的文档在检索结果中带来源标识")
    void sourceIdsAreTraceableThroughTheCapability() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));

        KnowledgeDocument ingested = capability.ingest("kb", document("src-traceable", "可回溯内容"));
        List<KnowledgeDocument> hits = capability.retrieve("kb", "可回溯");

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).sourceId()).isEqualTo("src-traceable");
        assertThat(hits.get(0).sourceId()).isEqualTo(ingested.sourceId());
    }

    // ---- 5.6 入库契约 ----------------------------------------------------------------

    @Test
    @DisplayName("5.6 入库后可被检索命中")
    void ingestedDocumentIsRetrievable() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));

        capability.ingest("kb", document("src-hit", "入库后可被命中的内容"));

        assertThat(capability.retrieve("kb", "命中")).hasSize(1);
    }

    @Test
    @DisplayName("5.6 重复入库产生可识别的更新，不产生静默重复")
    void repeatedIngestIsRecognizableAsAnUpdate() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));

        capability.ingest("kb", document("src-dup", "第一版内容"));
        capability.ingest("kb", document("src-dup", "第二版内容"));

        List<KnowledgeDocument> hits = capability.retrieve("kb", "内容");
        assertThat(hits)
                .as("重复入库不得产生静默重复")
                .hasSize(1);
        assertThat(hits.get(0).content()).isEqualTo("第二版内容");
        assertThat(capability.provider().ingestedSourceIds("kb"))
                .as("重复入库可被识别 —— 该来源仍只对应一份生效文档")
                .containsExactly("src-dup");
    }

    // ---- 5.7 注入约束 ----------------------------------------------------------------

    @Test
    @DisplayName("5.7 检索结果注入到固定优先级位置 RAG")
    void retrievalIsInjectedAtTheFixedRagPriority() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of("knowledgeIds", List.of("kb"))));
        capability.ingest("kb", document("src-1", "注入的内容"));

        capability.contributeRetrieval(fixture.context(), "kb", "注入");

        List<PromptFragment> ragFragments = fixture.fragments().stream()
                .filter(fragment -> fragment.priority() == PromptPriority.RAG)
                .toList();
        assertThat(ragFragments)
                .as("检索结果必须注入 PromptPriority.RAG")
                .isNotEmpty();
        assertThat(ragFragments.get(0).content())
                .as("注入内容必须携带来源标识")
                .contains("src-1");
    }

    @Test
    @DisplayName("5.7 RAG 位置之后的其他提示词内容顺序不变")
    void fragmentsAfterRagKeepTheirOrder() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));
        capability.ingest("kb", document("src-1", "可被检索到的内容"));

        fixture.context().contributePrompt(PromptPriority.CURRENT_TASK, "本轮任务指令");
        capability.contributeRetrieval(fixture.context(), "kb", "检索到");

        // 合成后的提示词才是「注入位置」的真实体现 ——
        // 片段列表按贡献顺序记录，而 PromptComposer 按优先级稳定排序。
        String composed = new PromptComposer(fixture.fragments()).render();

        int ragIndex = composed.indexOf("[来源 src-1]");
        int taskIndex = composed.indexOf("本轮任务指令");

        assertThat(ragIndex).as("检索结果必须出现在合成后的提示词中").isNotNegative();
        assertThat(taskIndex).as("本轮任务指令必须出现在合成后的提示词中").isNotNegative();
        assertThat(ragIndex)
                .as("RAG（600）必须排在 CURRENT_TASK（700）之前 —— 注入位置固定")
                .isLessThan(taskIndex);
    }

    @Test
    @DisplayName("5.7 检索结果只注入 RAG 位置，不注入到其他位置")
    void retrievalIsNotInjectedAtOtherPriorities() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));
        capability.ingest("kb", document("src-1", "只进 RAG 位置的内容"));

        capability.contributeRetrieval(fixture.context(), "kb", "只进");

        List<PromptFragment> nonRag = fixture.fragments().stream()
                .filter(fragment -> fragment.priority() != PromptPriority.RAG)
                .filter(fragment -> fragment.content().contains("只进 RAG 位置的内容"))
                .toList();

        assertThat(nonRag)
                .as("检索结果 SHALL NOT 注入到 RAG 以外的位置")
                .isEmpty();
    }

    @Test
    @DisplayName("5.7 注入数量受能力配置声明的上限约束")
    void injectedCountRespectsTheDeclaredInjectLimit() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of("topK", 10, "injectLimit", 2)));

        for (int index = 1; index <= 5; index++) {
            capability.ingest("kb", document("src-" + index, "第 " + index + " 篇内容"));
        }

        List<KnowledgeDocument> injected = capability.inject("kb", "篇内容");

        assertThat(injected)
                .as("注入数量不得超过声明的上限")
                .hasSize(2);
        assertThat(capability.injectLimit()).isEqualTo(2);
    }

    @Test
    @DisplayName("5.7 知识库不可用时降级为无检索结果继续运行，不中断")
    void retrievalFailureDegradesToNoResultsWithoutInterrupting() {
        FailingProvider provider = new FailingProvider();
        RagCapability capability = new RagCapability(provider);
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));

        List<KnowledgeDocument> injected = capability.inject("kb", "查询");

        assertThat(injected)
                .as("检索失败必须降级为无检索结果，而不是抛异常中断运行")
                .isEmpty();
        assertThat(fixture.auditRecords())
                .as("检索失败必须被记录")
                .isNotEmpty();
        assertThat(fixture.auditRecords().get(0))
                .as("失败记录必须指明是哪个知识库")
                .contains("kb");
    }

    @Test
    @DisplayName("5.7 检索失败时不贡献任何提示词片段")
    void retrievalFailureContributesNoPromptFragment() {
        FailingProvider provider = new FailingProvider();
        RagCapability capability = new RagCapability(provider);
        KnowledgeFixture fixture = new KnowledgeFixture(capability);
        fixture.assemble(spec("rag.generic", Map.of()));

        capability.contributeRetrieval(fixture.context(), "kb", "查询");

        assertThat(fixture.fragments().stream()
                .filter(fragment -> fragment.priority() == PromptPriority.RAG).toList())
                .as("降级为无检索结果时不得注入片段")
                .isEmpty();
    }

    // ---- 反证与配置 ------------------------------------------------------------------

    @Test
    @DisplayName("反证：能力未注册时，其提示词贡献不存在")
    void ragContributesNothingWhenNotRegistered() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());
        // 注册表故意不注册该能力 —— 定义里也不声明它。
        KnowledgeFixture fixture = new KnowledgeFixture();
        fixture.assemble(specWithoutCapability());

        assertThat(fixture.fragments().stream()
                .filter(fragment -> fragment.priority() == PromptPriority.RAG).toList())
                .as("移除能力后，提示词贡献确实消失")
                .isEmpty();
    }

    @Test
    @DisplayName("5.7 能力未装配时其入口不可用")
    void capabilityIsInertWhenNotAssembled() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());

        assertThatThrownBy(() -> capability.retrieve("kb", "查询"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.ingest("kb", document("src", "内容")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("配置非法时被拒绝")
    void invalidConfigurationIsRejected() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());

        assertThatThrownBy(() -> capability.validate(
                context(spec("rag.generic", Map.of("topK", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("topK");
        assertThatThrownBy(() -> capability.validate(
                context(spec("rag.generic", Map.of("injectLimit", -1)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("injectLimit");
    }

    // ---- 配置键生效性守护（审查 Important 1）---------------------------------------------

    @Test
    @DisplayName("配置键生效性：provider 配置真正选择后端 —— 改配置即换后端")
    void providerConfigurationSelectsTheBackend() {
        // 两个后端各自可辨 —— 用不同的注入行为区分。
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider())
                .register(new RecordingProvider("http-retrieval"));
        RagCapability capability = new RagCapability(registry, new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        fixture.assemble(spec("rag.generic", Map.of("provider", "http-retrieval")));

        assertThat(capability.provider().id())
                .as("provider 配置必须真的选中对应的后端")
                .isEqualTo("http-retrieval");
    }

    @Test
    @DisplayName("配置键生效性：换 provider 即换后端，同一份定义结构无需修改")
    void changingProviderSwitchesBackendWithoutChangingDefinition() {
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider())
                .register(new RecordingProvider("http-retrieval"));
        RagCapability capability = new RagCapability(registry, new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        fixture.assemble(spec("rag.generic", Map.of("provider", "local-lexical")));
        assertThat(capability.provider().id()).isEqualTo("local-lexical");

        // 同一份定义模板，只换 provider 配置值。
        fixture.assemble(spec("rag.generic", Map.of("provider", "http-retrieval")));
        assertThat(capability.provider().id())
                .as("只改 provider 配置即换后端")
                .isEqualTo("http-retrieval");
        assertThat(fixture.assembledSpec().capabilities().get(0).config())
                .as("定义中仍只出现 provider 配置值，不出现任何技术栈细节")
                .containsOnlyKeys("provider");
    }

    @Test
    @DisplayName("配置键生效性：默认后端不可用 + 配置指向可用后端 → 装配成功，生效后端是配置的那个")
    void unavailableDefaultProviderDoesNotBlockAConfiguredAvailableProvider() {
        // 复审 Important A 的复现场景：
        // 默认后端（RAG HTTP 服务）不可用，配置把 provider 切到 local-lexical 降级。
        // 装配期检查的必须是「按配置解析出的后端」，
        // 而不是「构造注入的默认后端」——
        // 后者会让降级配置在最需要它的场景下失效。
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider());
        RagCapability capability = new RagCapability(registry, new UnavailableProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        fixture.assemble(spec("rag.generic", Map.of("provider", "local-lexical")));

        assertThat(capability.provider().id())
                .as("默认后端不可用不得阻止装配 —— 生效后端必须是配置指定的那个")
                .isEqualTo("local-lexical");
    }

    @Test
    @DisplayName("配置键生效性：未注册的 provider 在装配期失败，不静默回退")
    void unregisteredProviderFailsAtAssemblyTimeWithoutFallback() {        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider());
        RagCapability capability = new RagCapability(registry, new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(
                spec("rag.generic", Map.of("provider", "no-such-provider"))))
                .as("未注册的后端必须在装配期失败")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no-such-provider");
        assertThat(capability.assembled())
                .as("装配失败后不得残留已装配状态")
                .isFalse();
    }

    @Test
    @DisplayName("配置键生效性：已注册但当前环境不可用的 provider 在装配期失败，不静默回退")
    void unavailableConfiguredProviderFailsAtAssemblyTimeWithoutFallback() {
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider())
                .register(new UnavailableProvider());
        RagCapability capability = new RagCapability(registry, new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(
                spec("rag.generic", Map.of("provider", "unavailable"))))
                .as("不可用的后端必须在装配期失败并指明不可用")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用")
                .hasMessageContaining("unavailable");
        assertThat(capability.assembled())
                .as("装配失败后不得残留已装配状态")
                .isFalse();
    }

    @Test
    @DisplayName("配置键生效性：provider 取值非法时被拒绝")
    void invalidProviderValueIsRejected() {
        RagCapability capability = new RagCapability(new LocalLexicalKnowledgeProvider());

        assertThatThrownBy(() -> capability.validate(
                context(spec("rag.generic", Map.of("provider", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("provider");
    }

    @Test
    @DisplayName("配置键生效性：schema 枚举的每个 provider 取值都能匹配到已注册后端")
    void everySchemaProviderValueMatchesARegisteredBackend() {
        KnowledgeProviderRegistry registry = new KnowledgeProviderRegistry()
                .register(new LocalLexicalKnowledgeProvider())
                .register(new RecordingProvider("http-retrieval"));
        RagCapability capability = new RagCapability(registry, new LocalLexicalKnowledgeProvider());
        KnowledgeFixture fixture = new KnowledgeFixture(capability);

        for (String providerId : RagCapability.SUPPORTED_PROVIDERS) {
            fixture.assemble(spec("rag.generic", Map.of("provider", providerId)));
            assertThat(capability.provider())
                    .as("schema 枚举取值 " + providerId + " 必须能匹配到一个后端")
                    .isNotNull();
        }
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 构造一篇文档。 */
    private static KnowledgeDocument document(String sourceId, String content) {
        return new KnowledgeDocument(sourceId, content, Map.of("author", "alice"));
    }

    /** 知识检索能力的装配夹具。 */
    private static final class KnowledgeFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        /** 装配期收集到的审计记录。 */
        private final List<String> auditRecords = new ArrayList<>();

        /** 装配所用的上下文。 */
        private final CapabilityContext context;

        /** 本次装配的定义。 */
        private AgentSpec assembledSpec;

        KnowledgeFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
            this.context = new Context(null, null, fragments, auditRecords);
        }

        void assemble(AgentSpec spec) {
            this.assembledSpec = spec;
            CapabilityContext context = new Context(spec, null, fragments, auditRecords);
            CapabilityAssembly assembly = registry.assemble(spec, context);
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
            HarnessAgentFacade.create((HarnessAgentBuilder) assembly.builder());
        }

        CapabilityContext context() {
            return context;
        }

        List<PromptFragment> fragments() {
            return fragments;
        }

        List<String> auditRecords() {
            return auditRecords;
        }

        AgentSpec assembledSpec() {
            return assembledSpec;
        }
    }

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(String capabilityId, Map<String, Object> config) {
        return new AgentSpec(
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

    /** 构造一份不声明任何能力的智能体定义 —— 用于「能力未注册」的反证。 */
    private static AgentSpec specWithoutCapability() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        return new Context(spec, null, new ArrayList<>(), new ArrayList<>());
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        private final AgentSpec spec;
        private final String capabilityId;
        private final List<PromptFragment> shared;
        private final List<String> auditRecords;

        Context(
                AgentSpec spec,
                String capabilityId,
                List<PromptFragment> shared,
                List<String> auditRecords) {
            this.spec = spec;
            this.capabilityId = capabilityId;
            this.shared = shared;
            this.auditRecords = auditRecords;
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
            return (action, detail) -> auditRecords.add(action + "|" + detail);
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
            return new Context(spec, childCapabilityId, shared, auditRecords);
        }
    }

    /** 不可用的后端 —— 用于验证装配期失败。 */
    /** 可辨识标识的记录型后端 —— 用于验证 provider 配置真的选中了它。 */
    private static final class RecordingProvider implements KnowledgeProvider {

        /** 后端标识。 */
        private final String providerId;

        RecordingProvider(String providerId) {
            this.providerId = providerId;
        }

        @Override
        public String id() {
            return providerId;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
            return document;
        }

        @Override
        public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
            return List.of();
        }

        @Override
        public Set<String> ingestedSourceIds(String knowledgeId) {
            return Set.of();
        }
    }

    private static final class UnavailableProvider implements KnowledgeProvider {

        @Override
        public String id() {
            return "unavailable";
        }

        @Override
        public boolean available() {
            return false;
        }

        @Override
        public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
            throw new KnowledgeProvider.KnowledgeProviderException("不可用");
        }

        @Override
        public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
            throw new KnowledgeProvider.KnowledgeProviderException("不可用");
        }

        @Override
        public Set<String> ingestedSourceIds(String knowledgeId) {
            return Set.of();
        }
    }

    /** 检索总是失败的后端 —— 用于验证降级语义。 */
    private static final class FailingProvider implements KnowledgeProvider {

        @Override
        public String id() {
            return "failing";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
            throw new KnowledgeProvider.KnowledgeProviderException("写入失败");
        }

        @Override
        public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
            throw new KnowledgeProvider.KnowledgeProviderException("检索失败：服务不可达");
        }

        @Override
        public Set<String> ingestedSourceIds(String knowledgeId) {
            return Set.of();
        }
    }
}
