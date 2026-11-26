package io.github.itaudio.agentplatform.core.capability.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.core.memory.episodic.ConsolidationService;
import io.github.itaudio.agentplatform.core.memory.episodic.DecayPolicy;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.LongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 记忆层的<b>存储选择</b>守护 —— {@code store} 配置键的生效性。
 *
 * <p><b>为什么单独成类</b>：{@code store} 与 {@code rag.generic.provider}
 * 是<b>完全同型</b>的问题 —— 配置被接受、被校验通过，却从不改变任何行为。
 * 本类断言「配置值真的选中了生效的存储」，且断言必须能区分
 * 「用了配置值」与「用了默认值」。
 *
 * <p><b>关键约束</b>：断言一律经能力自身的入口
 * （{@link LongTermMemoryCapability#store()} /
 * {@link EpisodicMemoryCapability#store()}），
 * <b>不经</b> adapter 门面 —— 测邻居不测被测对象，等于没测能力本身。
 */
class MemoryStoreSelectionTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 长期记忆：store 配置生效性 -----------------------------------------------------

    @Test
    @DisplayName("配置键生效性：memory.longterm 的 store 配置选中注册的存储")
    void longTermStoreConfigurationSelectsTheRegisteredStore() {
        RecordingLongTermStore defaultStore = new RecordingLongTermStore();
        RecordingLongTermStore pgVectorStore = new RecordingLongTermStore();
        LongTermStoreRegistry registry = new LongTermStoreRegistry()
                .register(LongTermMemoryCapability.STORE_PG_VECTOR, pgVectorStore);
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(registry, defaultStore, Clock.systemUTC());
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm", Map.of("store", "PG_VECTOR")));

        assertThat(capability.store())
                .as("store 配置必须真的选中注册的存储")
                .isSameAs(pgVectorStore);
        assertThat(capability.store())
                .as("生效存储不得是构造注入的默认存储")
                .isNotSameAs(defaultStore);
    }

    @Test
    @DisplayName("配置键生效性：memory.longterm 的 store 配置为 IN_MEMORY 时用构造注入的存储")
    void longTermInMemoryStoreKeepsTheInjectedStore() {
        RecordingLongTermStore defaultStore = new RecordingLongTermStore();
        LongTermStoreRegistry registry = new LongTermStoreRegistry()
                .register(LongTermMemoryCapability.STORE_PG_VECTOR, new RecordingLongTermStore());
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(registry, defaultStore, Clock.systemUTC());
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm", Map.of("store", "IN_MEMORY")));

        assertThat(capability.store())
                .as("IN_MEMORY 表示「用构造注入的那个存储」")
                .isSameAs(defaultStore);
    }

    @Test
    @DisplayName("配置键生效性：memory.longterm 的 store 未注册时装配期失败，不静默回退")
    void longTermUnregisteredStoreFailsAtAssemblyTimeWithoutFallback() {
        RecordingLongTermStore defaultStore = new RecordingLongTermStore();
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(defaultStore, Clock.systemUTC());
        MemoryFixture fixture = new MemoryFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(
                spec("memory.longterm", Map.of("store", "PG_VECTOR"))))
                .as("未注册的存储必须在装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PG_VECTOR");
        assertThat(capability.assembled())
                .as("装配失败后不得残留已装配状态")
                .isFalse();
    }

    @Test
    @DisplayName("配置键生效性：memory.longterm 的 store 取值非法时被拒绝")
    void longTermInvalidStoreValueIsRejected() {
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(new RecordingLongTermStore(), Clock.systemUTC());

        assertThatThrownBy(() -> capability.validate(
                context(spec("memory.longterm", Map.of("store", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("store");
    }

    // ---- 情景记忆：store 配置生效性 -----------------------------------------------------

    @Test
    @DisplayName("配置键生效性：memory.episodic 的 store 配置选中注册的存储")
    void episodicStoreConfigurationSelectsTheRegisteredStore() {
        RecordingEpisodicStore defaultStore = new RecordingEpisodicStore();
        RecordingEpisodicStore mem0Store = new RecordingEpisodicStore();
        EpisodicStoreRegistry registry = new EpisodicStoreRegistry()
                .register(EpisodicMemoryCapability.STORE_MEM0, mem0Store);
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                registry,
                defaultStore,
                new DecayPolicy(Duration.ofHours(72), 0.1d),
                new ConsolidationService(),
                Clock.systemUTC());
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic", Map.of("store", "MEM0")));

        assertThat(capability.store())
                .as("store 配置必须真的选中注册的存储")
                .isSameAs(mem0Store);
        assertThat(capability.store())
                .as("生效存储不得是构造注入的默认存储")
                .isNotSameAs(defaultStore);
    }

    @Test
    @DisplayName("配置键生效性：memory.episodic 的 store 未注册时装配期失败，不静默回退")
    void episodicUnregisteredStoreFailsAtAssemblyTimeWithoutFallback() {
        EpisodicMemoryCapability capability =
                new EpisodicMemoryCapability(new RecordingEpisodicStore());
        MemoryFixture fixture = new MemoryFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(
                spec("memory.episodic", Map.of("store", "MEM0"))))
                .as("未注册的存储必须在装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEM0");
        assertThat(capability.assembled())
                .as("装配失败后不得残留已装配状态")
                .isFalse();
    }

    @Test
    @DisplayName("配置键生效性：memory.episodic 的 store 取值非法时被拒绝")
    void episodicInvalidStoreValueIsRejected() {
        EpisodicMemoryCapability capability =
                new EpisodicMemoryCapability(new RecordingEpisodicStore());

        assertThatThrownBy(() -> capability.validate(
                context(spec("memory.episodic", Map.of("store", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("store");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 记忆能力的装配夹具：一次性装配。 */
    private static final class MemoryFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        MemoryFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            HarnessAgentFacade.create((HarnessAgentBuilder) assembly.builder());
        }
    }

    /** 记录型长期记忆存储 —— 用身份即可辨认生效的是哪一个。 */
    private static final class RecordingLongTermStore implements LongTermStore {

        @Override
        public MemoryRecord remember(String content) {
            return new MemoryRecord("id", "tenant", "owner", content, 1.0d, Instant.now());
        }

        @Override
        public MemoryRecord remember(String content, double weight) {
            return new MemoryRecord("id", "tenant", "owner", content, weight, Instant.now());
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
        public List<MemoryRecord> archived(int topK) {
            return List.of();
        }

        @Override
        public Optional<MemoryRecord> consolidate(List<String> ids) {
            return Optional.empty();
        }
    }

    /** 记录型情景记忆存储 —— 用身份即可辨认生效的是哪一个。 */
    private static final class RecordingEpisodicStore implements EpisodicStore {

        @Override
        public Episode append(String content) {
            return new Episode("id", "tenant", "owner", content, 1.0d, Instant.now(), false);
        }

        @Override
        public Episode append(String content, double weight) {
            return new Episode("id", "tenant", "owner", content, weight, Instant.now(), false);
        }

        @Override
        public List<Episode> recall(String query, int topK) {
            return List.of();
        }

        @Override
        public List<Episode> all() {
            return List.of();
        }

        @Override
        public List<Episode> archived(int topK) {
            return List.of();
        }

        @Override
        public boolean archive(String id) {
            return false;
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

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        List<PromptFragment> fragments = new ArrayList<>();
        return new Context(spec, null, fragments);
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        /** 能力定义。 */
        private final AgentSpec spec;

        /** 能力标识。 */
        private final String capabilityId;

        /** 共享的提示词片段。 */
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
