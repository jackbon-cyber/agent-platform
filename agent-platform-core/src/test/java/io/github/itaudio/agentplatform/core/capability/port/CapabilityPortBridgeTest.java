package io.github.itaudio.agentplatform.core.capability.port;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.TestModel;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiringOptions;
import io.github.itaudio.agentplatform.core.capability.knowledge.RagCapability;
import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.message.MessageBusRegistry;
import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.message.MessageBusPort;
import io.github.itaudio.agentplatform.spi.message.MessageEnvelope;
import io.github.itaudio.agentplatform.spi.port.PortBindingRecord;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationSupplier;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 能力侧桥接适配器的验收测试 —— 端口选中的实现必须<b>真的</b>被能力用到。
 *
 * <p><b>它守的是「配置生效」这条因果链的最后一环</b>：
 * 部署配置选了某个端口实现 →
 * 端口解析出该实现 →
 * 绑定把它接到能力侧 →
 * <b>运行期能力真的调用到它</b>。
 *
 * <p><b>为什么最后一环必须单独守</b>：
 * 前三环任何一环断了，症状都是「检索结果为空」「记忆写不进去」——
 * 这些症状<b>远离病因</b>，
 * 排查方向会被彻底引偏（去查检索算法、查数据库连接）。
 * 只有「能力真的调到了那个实例」这条断言，
 * 才能把「配置没生效」与「配置生效了但实现有问题」区分开。
 *
 * <p><b>为什么用「计数型假实现」</b>：
 * 断言「结果内容」会被实现细节干扰；
 * 断言「被调用过几次」直接命中「配置有没有接上」这件事本身。
 */
class CapabilityPortBridgeTest {

    /** 知识检索端口标识。 */
    private static final String RETRIEVER_PORT_ID = "knowledge.retriever";

    /** 语义记忆端口标识。 */
    private static final String MEMORY_PORT_ID = "memory.semantic";

    /** 消息总线端口标识。 */
    private static final String MESSAGE_BUS_PORT_ID = "message.bus";

    /** 端口实现标识 —— 假检索器。 */
    private static final String RETRIEVER_IMPLEMENTATION_ID = "knowledge.retriever.recording";

    /** 端口实现标识 —— 假记忆存储。 */
    private static final String MEMORY_IMPLEMENTATION_ID = "memory.semantic.recording";

    /** 端口实现标识 —— 假消息总线。 */
    private static final String MESSAGE_BUS_IMPLEMENTATION_ID = "message.bus.recording";

    /** 桥接后的检索结果文本 —— 用于断言「能力拿到的是端口实现的结果」。 */
    private static final String BRIDGED_RETRIEVAL_CONTENT = "来自端口实现的检索结果";

    @BeforeAll
    static void registerTestModel() {
        // 框架在装配期就要解析模型标识 —— 不注册测试模型就没有任何定义能装配成功。
        TestModel.register();
    }

    @Test
    @DisplayName("桥接 端口选中的知识检索实现被能力真正调用")
    void portSelectedRetrieverIsActuallyInvokedByTheCapability() {
        RecordingRetriever retriever = new RecordingRetriever();
        DefaultPortRegistry portRegistry =
                portRegistryWith(retriever, RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of(
                RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID));
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        RagCapability rag = capabilityOf(assembly, RagCapability.CAPABILITY_ID);
        List<KnowledgeDocument> documents = rag.retrieve("kb-1", "检索词");

        assertThat(retriever.invocations())
                .as("部署配置选中的检索实现必须被能力真正调用 —— "
                        + "否则「配置选了 pgvector 却仍在用本地词形检索」这类症状无从区分")
                .isGreaterThan(0);
        assertThat(documents)
                .as("能力拿到的必须是端口实现的检索结果")
                .extracting(KnowledgeDocument::content)
                .containsExactly(BRIDGED_RETRIEVAL_CONTENT);
    }

    @Test
    @DisplayName("桥接 端口选中的语义记忆存储被能力真正使用")
    void portSelectedSemanticStoreIsActuallyUsedByTheCapability() {
        RecordingStore store = new RecordingStore();
        DefaultPortRegistry portRegistry =
                portRegistryWith(store, MEMORY_PORT_ID, MEMORY_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of(
                MEMORY_PORT_ID, MEMORY_IMPLEMENTATION_ID));
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("memory.longterm", Map.of("store", "IN_MEMORY"))));

        LongTermMemoryCapability memory =
                capabilityOf(assembly, LongTermMemoryCapability.CAPABILITY_ID);
        memory.remember("一条记忆");

        assertThat(store.writtenContents())
                .as("部署配置选中的记忆存储必须真正被写入 —— "
                        + "否则「配置选了 pgvector 记忆却仍写进内存态」无从察觉")
                .containsExactly("一条记忆");
    }

    @Test
    @DisplayName("桥接 绑定结果记进装配快照 —— 接到了哪里必须可追溯")
    void bindingResultIsRecordedInTheAssemblySnapshot() {
        RecordingRetriever retriever = new RecordingRetriever();
        DefaultPortRegistry portRegistry =
                portRegistryWith(retriever, RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of(
                RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID));
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        RecordingSnapshotStore snapshotStore = new RecordingSnapshotStore();
        AgentSpec spec = specWith(Map.of("rag.generic", Map.of("provider", "default")));
        AgentAssembler.create(registry).assemble(spec, context(spec, snapshotStore));

        List<PortBindingRecord> bindings = snapshotStore.lastSnapshot().portBindings();
        assertThat(bindings)
                .as("绑定结果必须进快照 —— 否则事后无从回答「接到了哪里」")
                .hasSize(1);
        PortBindingRecord binding = bindings.get(0);
        assertThat(binding.portId()).isEqualTo(RETRIEVER_PORT_ID);
        assertThat(binding.implementationId()).isEqualTo(RETRIEVER_IMPLEMENTATION_ID);
        assertThat(binding.capabilityId()).isEqualTo(RagCapability.CAPABILITY_ID);
        assertThat(binding.bindingTarget()).isNotBlank();
    }

    @Test
    @DisplayName("桥接 端口解析结果与绑定结果成对出现 —— 选了谁与接到了哪里必须一致")
    void resolutionAndBindingArePaired() {
        RecordingRetriever retriever = new RecordingRetriever();
        DefaultPortRegistry portRegistry =
                portRegistryWith(retriever, RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of(
                RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID));
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        List<PortResolution> resolutions = assembly.portResolutions();
        List<PortBindingRecord> bindings = assembly.portBindings();
        assertThat(resolutions).isNotEmpty();
        assertThat(bindings).isNotEmpty();
        assertThat(bindings.get(0).implementationId())
                .as("绑定记录的实现标识必须与解析结果一致 —— "
                        + "两者对不上说明「选了谁」与「接到了哪里」脱节")
                .isEqualTo(resolutions.get(0).implementationId());
        assertThat(bindings.get(0).portId()).isEqualTo(resolutions.get(0).portId());
    }

    @Test
    @DisplayName("桥接 未接入端口绑定时能力行为不变 —— 既有语义不受影响")
    void capabilityBehaviourIsUnchangedWithoutPortBinding() {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(registry, wiringOptions());

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        RagCapability rag = capabilityOf(assembly, RagCapability.CAPABILITY_ID);
        // 本地词形检索后端是平台内置的 —— 未接入端口绑定时它照常工作。
        assertThat(rag.retrieve("kb-1", "检索词"))
                .as("未接入端口绑定时，知识检索仍走平台内置后端")
                .isNotNull();
        assertThat(assembly.portBindings())
                .as("未接入端口绑定时不得产生绑定记录")
                .isEmpty();
    }

    @Test
    @DisplayName("桥接 未声明端口时不得凭空产生绑定记录")
    void noPortDeclarationMeansNoBindingRecord() {
        DefaultPortRegistry portRegistry = portRegistryWith(
                new RecordingRetriever(), RETRIEVER_PORT_ID, RETRIEVER_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of());
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        assertThat(assembly.portResolutions())
                .as("未声明端口时不得凭空产生端口记录")
                .isEmpty();
        assertThat(assembly.portBindings())
                .as("未声明端口时不得凭空产生绑定记录")
                .isEmpty();
    }

    @Test
    @DisplayName("桥接 部署配置选中的消息总线被登记为部署级默认总线")
    void portSelectedMessageBusBecomesTheDeploymentDefault() {
        RecordingMessageBus bus = new RecordingMessageBus();
        DefaultPortRegistry portRegistry =
                portRegistryWith(bus, MESSAGE_BUS_PORT_ID, MESSAGE_BUS_IMPLEMENTATION_ID);

        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry = registry(portRegistry, targets, Map.of(
                MESSAGE_BUS_PORT_ID, MESSAGE_BUS_IMPLEMENTATION_ID));
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        CapabilityAssembly assembly = assemble(
                registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        MessageBusRegistry messageBuses = targets.find(MessageBusRegistry.class)
                .orElseThrow(() -> new IllegalStateException("消息总线注册表未登记"));
        assertThat(messageBuses.deploymentDefault())
                .as("部署配置选中的消息总线必须被登记为部署级默认总线 —— "
                        + "否则「换消息队列只改 adapter」只兑现到契约层")
                .containsSame(bus);
        assertThat(messageBuses.deploymentDefaultDegraded())
                .as("非降级实现不得被标记为降级 —— 谎报会让降级事实失真")
                .isFalse();
        assertThat(assembly.portBindings())
                .as("消息总线的绑定结果必须记进装配结果")
                .anySatisfy(binding -> {
                    assertThat(binding.portId()).isEqualTo(MESSAGE_BUS_PORT_ID);
                    assertThat(binding.implementationId()).isEqualTo(MESSAGE_BUS_IMPLEMENTATION_ID);
                });
    }

    @Test
    @DisplayName("桥接 消息总线未接入端口绑定时不产生部署级默认总线")
    void messageBusStaysAbsentWithoutPortBinding() {
        CapabilitySideTargets targets = new CapabilitySideTargets();
        DefaultCapabilityRegistry registry =
                registry(new DefaultPortRegistry(), targets, Map.of());
        DefaultCapabilityWiring.registerInto(registry, wiringOptions(), targets);

        assemble(registry, specWith(Map.of("rag.generic", Map.of("provider", "default"))));

        MessageBusRegistry messageBuses = targets.find(MessageBusRegistry.class)
                .orElseThrow(() -> new IllegalStateException("消息总线注册表未登记"));
        assertThat(messageBuses.deploymentDefault())
                .as("未接入端口绑定时不得凭空产生部署级默认总线 —— "
                        + "那会让「没配消息队列」变成「静默用某条总线」")
                .isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一个只登记单个端口实现的注册表。
     *
     * @param instance         实现实例
     * @param portId           端口标识
     * @param implementationId 实现标识
     * @return 端口注册表
     */
    private static DefaultPortRegistry portRegistryWith(
            Object instance, String portId, String implementationId) {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.registerSupplier(new PortImplementationSupplier(
                portId,
                implementationId,
                false,
                10,
                () -> instance));
        return registry;
    }

    /**
     * 构造一个接入端口注册表与能力侧落点的能力注册表。
     *
     * @param portRegistry   端口注册表
     * @param targets        能力侧落点集合
     * @param explicitConfig 部署侧显式配置（端口标识 → 实现标识）
     * @return 能力注册表
     */
    private static DefaultCapabilityRegistry registry(
            DefaultPortRegistry portRegistry,
            CapabilitySideTargets targets,
            Map<String, String> explicitConfig) {
        return new DefaultCapabilityRegistry(
                HarnessAgentBuilder::new,
                portRegistry,
                explicitConfig,
                null,
                targets);
    }

    /**
     * 构造部署选项 —— 沙箱后端用替身，避免测试依赖本机 Docker 环境。
     *
     * @return 部署选项
     */
    private static DefaultCapabilityWiringOptions wiringOptions() {
        return new DefaultCapabilityWiringOptions(
                "src/main/resources/skills",
                "owner-bridge",
                new FixedTenant("tenant-bridge"),
                () -> new DefaultCapabilityWiring.SandboxBackendSelection(
                        "test-backend", new StubSandboxBackend(), ""));
    }

    /**
     * 执行一次装配 —— 返回装配结果，供断言取出能力实例。
     *
     * <p><b>为什么返回装配结果</b>：
     * 能力实例是<b>同一份</b>对象 ——
     * 装配期绑定端口实现后，运行期调用的必须还是它。
     * 若断言时重新装配一次，
     * 拿到的会是另一次装配的产物，绑定状态未必一致 ——
     * 那样断言的就是「另一次装配」，不是「本次装配」。
     *
     * @param registry 能力注册表
     * @param spec     智能体定义
     * @return 装配结果
     */
    private static CapabilityAssembly assemble(DefaultCapabilityRegistry registry, AgentSpec spec) {
        return registry.assemble(spec, context(spec, new RecordingSnapshotStore()));
    }

    /**
     * 从装配结果中取出指定能力实例。
     *
     * @param assembly     装配结果
     * @param capabilityId 能力标识
     * @param <T>          能力类型
     * @return 能力实例
     */
    @SuppressWarnings("unchecked")
    private static <T> T capabilityOf(CapabilityAssembly assembly, String capabilityId) {
        for (var capability : assembly.capabilities()) {
            if (capability.id().equals(capabilityId)) {
                return (T) capability;
            }
        }
        throw new IllegalStateException("装配结果中找不到能力: " + capabilityId);
    }

    /**
     * 构造只声明指定能力的智能体定义。
     *
     * @param capabilityConfigs 能力标识 → 配置映射
     * @return 智能体定义
     */
    private static AgentSpec specWith(Map<String, Map<String, Object>> capabilityConfigs) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : capabilityConfigs.entrySet()) {
            capabilities.add(new CapabilitySpec(entry.getKey(), entry.getValue()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("bridge-agent", "1.0.0", "能力侧桥接验证", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults(),
                null,
                null);
    }

    /**
     * 构造能力上下文。
     *
     * @param spec  智能体定义
     * @param store 快照存储
     * @return 能力上下文
     */
    private static CapabilityContext context(AgentSpec spec, AssemblySnapshotStore store) {
        return new SimpleContext(spec, store);
    }

    /**
     * 记录调用次数的假检索器 —— 断言「能力真的调到了它」。
     */
    private static final class RecordingRetriever implements KnowledgeRetrieverPort {

        /** 被调用的次数。 */
        private int invocations;

        @Override
        public List<RetrievalHit> retrieve(RetrievalQuery query) {
            this.invocations++;
            return List.of(new RetrievalHit(
                    "source-1",
                    0.99d,
                    BRIDGED_RETRIEVAL_CONTENT,
                    Map.of()));
        }

        @Override
        public PortCapability capability() {
            return PortCapability.of();
        }

        /**
         * 返回被调用次数。
         *
         * @return 被调用次数
         */
        int invocations() {
            return invocations;
        }
    }

    /**
     * 记录写入内容的假记忆存储 —— 断言「能力真的写到了它」。
     */
    private static final class RecordingStore implements SemanticMemoryStorePort {

        /** 被写入的内容。 */
        private final List<String> writtenContents = new ArrayList<>();

        @Override
        public MemoryRecord remember(String content) {
            this.writtenContents.add(content);
            return record(content);
        }

        @Override
        public MemoryRecord remember(String content, double weight) {
            this.writtenContents.add(content);
            return record(content);
        }

        @Override
        public List<MemoryRecord> search(String query, int topK) {
            return List.of();
        }

        @Override
        public Optional<MemoryRecord> find(String id) {
            return Optional.empty();
        }

        @Override
        public boolean forget(String id) {
            return false;
        }

        @Override
        public Optional<MemoryRecord> consolidate(List<String> ids) {
            return Optional.empty();
        }

        @Override
        public List<MemoryRecord> archived(int topK) {
            return List.of();
        }

        @Override
        public PortCapability capability() {
            return PortCapability.of();
        }

        /**
         * 构造一条记忆记录。
         *
         * @param content 记忆内容
         * @return 记忆记录
         */
        private MemoryRecord record(String content) {
            return new MemoryRecord(
                    "record-" + writtenContents.size(),
                    "tenant-bridge",
                    "owner-bridge",
                    content,
                    1.0d,
                    Instant.now());
        }

        /**
         * 返回被写入的内容。
         *
         * @return 被写入的内容
         */
        List<String> writtenContents() {
            return List.copyOf(writtenContents);
        }
    }

    /**
     * 记录发布内容的假消息总线 —— 断言「部署级默认总线真的是它」。
     */
    private static final class RecordingMessageBus implements MessageBusPort {

        /** 已发布的消息。 */
        private final List<MessageEnvelope> published = new ArrayList<>();

        @Override
        public void publish(MessageEnvelope envelope) {
            published.add(envelope);
        }

        @Override
        public void publishTransactional(MessageEnvelope envelope, Runnable localCommit) {
            published.add(envelope);
            // 本测试不验证事务语义 —— 但回调必须被调用，
            // 否则实现就违反了契约里「降级也必须执行本地提交」的约定。
            if (localCommit != null) {
                localCommit.run();
            }
        }

        @Override
        public List<MessageEnvelope> poll(String topic, int max, java.time.Duration timeout) {
            return List.of();
        }

        @Override
        public PortCapability capability() {
            return PortCapability.of();
        }

        /**
         * 返回已发布的消息。
         *
         * @return 消息清单
         */
        List<MessageEnvelope> published() {
            return List.copyOf(published);
        }
    }

    /**
     * 记录快照的存储 —— 供断言读取最后一次快照。
     */
    private static final class RecordingSnapshotStore implements AssemblySnapshotStore {
        /** 最后一次写入的快照。 */
        private AssemblySnapshot lastSnapshot;

        @Override
        public void save(AssemblySnapshot snapshot) {
            this.lastSnapshot = snapshot;
        }

        @Override
        public void recordFailure(AssemblyFailure failure) {
            // 本测试只关心成功路径。
        }

        @Override
        public Optional<AssemblySnapshot> findByAgentId(String agentId) {
            return Optional.ofNullable(lastSnapshot);
        }

        /**
         * 取最后一次快照。
         *
         * @return 快照
         */
        AssemblySnapshot lastSnapshot() {
            return lastSnapshot;
        }
    }

    /**
     * 极简的装配上下文实现。
     */
    private static final class SimpleContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 快照存储。 */
        private final AssemblySnapshotStore snapshotStore;

        /** 共享片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        SimpleContext(AgentSpec spec, AssemblySnapshotStore snapshotStore) {
            this.spec = spec;
            this.snapshotStore = snapshotStore;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-bridge";
        }

        @Override
        public CapabilityAudit audit() {
            return new NoopAudit();
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return snapshotStore;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority == null || content == null || content.isBlank()) {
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
            return new SimpleContext(spec, snapshotStore);
        }
    }

    /**
     * 什么都不做的审计出口。
     */
    private static final class NoopAudit implements CapabilityAudit {

        @Override
        public void record(String action, String detail) {
            // 本测试不关心动作级审计。
        }
    }

    /**
     * 固定租户解析器。
     */
    private static final class FixedTenant implements TenantResolver {

        /** 租户标识。 */
        private final String tenantId;

        FixedTenant(String tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public String currentTenant() {
            return tenantId;
        }
    }

    /**
     * 沙箱后端替身 —— 本测试不声明沙箱能力，它只用于避免依赖本机 Docker 环境。
     */
    private static final class StubSandboxBackend implements SandboxBackend {

        @Override
        public String id() {
            return "test-backend";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public SandboxInstance create(
                SandboxIsolationKey key, String image, SandboxPolicy policy) {
            throw new UnsupportedOperationException("测试替身不创建沙箱");
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            throw new UnsupportedOperationException("测试替身不执行命令");
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
            throw new UnsupportedOperationException("测试替身不回收沙箱");
        }

        @Override
        public List<String> listFiles(SandboxIsolationKey key) {
            throw new UnsupportedOperationException("测试替身不列举文件");
        }

        @Override
        public byte[] readFile(SandboxIsolationKey key, String filePath) {
            throw new UnsupportedOperationException("测试替身不读取文件");
        }

        @Override
        public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
            throw new UnsupportedOperationException("测试替身不投递产物");
        }
    }
}
