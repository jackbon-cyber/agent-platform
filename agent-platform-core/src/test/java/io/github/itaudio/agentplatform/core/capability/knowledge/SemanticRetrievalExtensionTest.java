package io.github.itaudio.agentplatform.core.capability.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.knowledge.InMemoryKnowledgeProvider;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import io.github.itaudio.agentplatform.spi.knowledge.SemanticRetrievalExtension;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 语义检索扩展接入点的守护（tasks.md 7.8）。
 *
 * <p><b>本期范围</b>：只保留<b>声明识别与接入契约</b>，
 * <b>不实现本体语义检索算法</b>。
 * 因此本类守护的是「接入点真的接上了」与「未声明时行为不变」这两件事。
 *
 * <p><b>关键断言</b>：
 * <ul>
 *   <li>未声明语义扩展时，检索行为与通用文档检索<b>完全一致</b>且<b>无额外开销</b>
 *       —— 通用后端<b>不被调用第二次</b>；</li>
 *   <li>声明了语义扩展时，检索走扩展路径，通用后端<b>不被调用</b>；</li>
 *   <li>声明了但扩展未注册 / 不可用 → <b>装配期失败</b>并指明不可用
 *       （不静默回退到通用检索）。</li>
 * </ul>
 */
class SemanticRetrievalExtensionTest {

    @Test
    @DisplayName("未声明语义扩展时检索行为与通用文档检索完全一致，且不产生额外开销")
    void withoutDeclarationTheBehaviourMatchesGenericRetrievalExactly() {
        CountingProvider provider = new CountingProvider();
        RagCapability capability = new RagCapability(provider);

        capability.onAssemblyStart();
        capability.validate(context(Map.of()));
        capability.apply(context(Map.of()), builder());

        List<KnowledgeDocument> documents = capability.retrieve("kb", "查询");

        assertThat(documents).hasSize(1);
        assertThat(provider.retrieveCalls)
                .as("未声明语义扩展时通用后端只被调用一次 —— 不得有第二次调用那样的额外开销")
                .isEqualTo(1);
        assertThat(capability.semanticExtension())
                .as("未声明语义扩展时不得凭空产生一个扩展")
                .isNull();
    }

    @Test
    @DisplayName("声明了语义扩展时检索走扩展路径，通用后端不被调用")
    void withDeclarationTheExtensionHandlesTheRetrieval() {
        CountingProvider provider = new CountingProvider();
        SemanticRetrievalExtensionRegistry registry = new SemanticRetrievalExtensionRegistry();
        registry.register(new RecordingExtension("semantic-a"));
        RagCapability capability = new RagCapability(null, provider, registry);

        capability.onAssemblyStart();
        capability.validate(context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "semantic-a")));
        capability.apply(context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "semantic-a")), builder());

        List<KnowledgeDocument> documents = capability.retrieve("kb", "查询");

        assertThat(documents).hasSize(1);
        assertThat(provider.retrieveCalls)
                .as("声明了语义扩展时通用后端不得被调用")
                .isZero();
        assertThat(capability.semanticExtension())
                .isNotNull()
                .extracting(SemanticRetrievalExtension::id)
                .isEqualTo("semantic-a");
    }

    @Test
    @DisplayName("声明了未注册的语义扩展时装配期失败并指明不可用 —— 不静默回退")
    void unregisteredExtensionFailsAtAssemblyTime() {
        CountingProvider provider = new CountingProvider();
        SemanticRetrievalExtensionRegistry registry = new SemanticRetrievalExtensionRegistry();
        RagCapability capability = new RagCapability(null, provider, registry);

        assertThatThrownBy(() -> capability.validate(
                context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "missing"))))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage())
                        .contains("missing")
                        .contains("不可用")
                        .contains("不做静默回退"));
    }

    @Test
    @DisplayName("声明了不可用的语义扩展时装配期失败")
    void unavailableExtensionFailsAtAssemblyTime() {
        CountingProvider provider = new CountingProvider();
        SemanticRetrievalExtensionRegistry registry = new SemanticRetrievalExtensionRegistry();
        registry.register(new RecordingExtension("broken", false));
        RagCapability capability = new RagCapability(null, provider, registry);

        assertThatThrownBy(() -> capability.validate(
                context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "broken"))))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage())
                        .contains("broken")
                        .contains("不可用"));
    }

    @Test
    @DisplayName("未注册任何语义检索扩展时声明扩展在装配期失败")
    void declaringAnExtensionWithoutAnyRegistryFailsAtAssemblyTime() {
        CountingProvider provider = new CountingProvider();
        RagCapability capability = new RagCapability(provider);

        assertThatThrownBy(() -> capability.validate(
                context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "semantic-a"))))
                .isInstanceOf(IllegalStateException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage()).contains("semantic-a"));
    }

    @Test
    @DisplayName("装配周期刷新语义扩展 —— 上一次声明的扩展不得在本次未声明时继续生效")
    void semanticExtensionIsResetOnEachAssembly() {
        CountingProvider provider = new CountingProvider();
        SemanticRetrievalExtensionRegistry registry = new SemanticRetrievalExtensionRegistry();
        registry.register(new RecordingExtension("semantic-a"));
        RagCapability capability = new RagCapability(null, provider, registry);

        capability.onAssemblyStart();
        capability.apply(context(Map.of(RagCapability.CONFIG_SEMANTIC_EXTENSION, "semantic-a")), builder());
        assertThat(capability.semanticExtension()).isNotNull();

        // 第二轮装配未声明语义扩展 —— 上一轮的扩展不得继续生效。
        capability.onAssemblyStart();
        capability.apply(context(Map.of()), builder());
        assertThat(capability.semanticExtension())
                .as("装配周期刷新后语义扩展必须回到未声明态")
                .isNull();
    }

    @Test
    @DisplayName("扩展注册表拒绝重复标识与空标识")
    void extensionRegistryRejectsInvalidRegistrations() {
        SemanticRetrievalExtensionRegistry registry = new SemanticRetrievalExtensionRegistry();
        registry.register(new RecordingExtension("semantic-a"));

        assertThatThrownBy(() -> registry.register(new RecordingExtension("semantic-a")))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage()).contains("重复"));
        assertThatThrownBy(() -> registry.register(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(registry.registeredIds()).containsExactly("semantic-a");
        assertThat(registry.find("semantic-a")).isNotNull();
        assertThat(registry.find("unknown")).isNull();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一个带指定配置的装配上下文。
     *
     * @param config 能力配置
     * @return 装配上下文
     */
    private static CapabilityContext context(Map<String, Object> config) {
        return new Context(config);
    }

    /**
     * 构造一个空构建器。
     *
     * @return 构建器
     */
    private static AgentBuilder builder() {
        return new NoopBuilder();
    }

    /**
     * 测试用的上下文实现。
     */
    private static final class Context implements CapabilityContext {

        private final Map<String, Object> config;

        Context(Map<String, Object> config) {
            this.config = config;
        }

        @Override
        public io.github.itaudio.agentplatform.spec.AgentSpec spec() {
            return new io.github.itaudio.agentplatform.spec.AgentSpec(
                    "v1",
                    "Agent",
                    new io.github.itaudio.agentplatform.spec.Metadata(
                            "a", "1.0.0", "描述", "owner"),
                    new io.github.itaudio.agentplatform.spec.ModelSpec(
                            "openai", "gpt-4.1", Map.of()),
                    "提示词",
                    List.of(new io.github.itaudio.agentplatform.spec.CapabilitySpec(
                            RagCapability.CAPABILITY_ID, config)),
                    List.of());
        }

        @Override
        public String tenantId() {
            return "tenant-1";
        }

        @Override
        public io.github.itaudio.agentplatform.spi.capability.CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore snapshotStore() {
            return io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore.noop();
        }

        @Override
        public void contributePrompt(
                io.github.itaudio.agentplatform.spi.prompt.PromptPriority priority, String content) {
        }

        @Override
        public List<io.github.itaudio.agentplatform.spi.prompt.PromptFragment> promptFragments() {
            return List.of();
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return this;
        }
    }

    /**
     * 空构建器。
     */
    private static final class NoopBuilder implements AgentBuilder {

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
        public AgentBuilder tool(
                String toolId, io.github.itaudio.agentplatform.spi.capability.CapabilityConfig config) {
            return this;
        }
    }

    /**
     * 记录调用次数的通用检索后端。
     */
    private static final class CountingProvider implements KnowledgeProvider {

        /** 检索调用次数。 */
        private int retrieveCalls;

        @Override
        public String id() {
            return "counting";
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
            retrieveCalls++;
            List<KnowledgeDocument> documents = new ArrayList<>();
            documents.add(new KnowledgeDocument("src-1", "内容", Map.of()));
            return List.copyOf(documents);
        }

        @Override
        public java.util.Set<String> ingestedSourceIds(String knowledgeId) {
            return java.util.Set.of("src-1");
        }
    }

    /**
     * 记录调用次数的语义检索扩展。
     */
    private static final class RecordingExtension implements SemanticRetrievalExtension {

        private final String extensionId;

        private final boolean extensionAvailable;

        RecordingExtension(String extensionId) {
            this(extensionId, true);
        }

        RecordingExtension(String extensionId, boolean extensionAvailable) {
            this.extensionId = extensionId;
            this.extensionAvailable = extensionAvailable;
        }

        @Override
        public String id() {
            return extensionId;
        }

        @Override
        public boolean available() {
            return extensionAvailable;
        }

        @Override
        public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
            List<KnowledgeDocument> documents = new ArrayList<>();
            documents.add(new KnowledgeDocument("src-semantic", "语义内容", Map.of()));
            return List.copyOf(documents);
        }
    }

    /**
     * 保留 {@link InMemoryKnowledgeProvider} 的可达性 ——
     * 语义扩展与通用后端是两条<b>并列</b>的检索路径。
     *
     * @return 永远返回 {@code null}；本方法仅为 javadoc 交叉引用而存在
     */
    static Class<?> genericProviderType() {
        return InMemoryKnowledgeProvider.class;
    }

    /**
     * 保留 {@link AgentCapability} 的可达性。
     *
     * @return 永远返回 {@code null}；本方法仅为 javadoc 交叉引用而存在
     */
    static Class<?> capabilityType() {
        return AgentCapability.class;
    }
}
