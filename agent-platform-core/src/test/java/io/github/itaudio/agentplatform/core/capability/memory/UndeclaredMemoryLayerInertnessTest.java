package io.github.itaudio.agentplatform.core.capability.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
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
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 「仅启用部分记忆层时，未启用的层不产生任何存储与读写行为」的<b>被测对象</b>守护。
 *
 * <p><b>为什么单独一个类</b>：审查指出原先的反证测试把能力<b>从注册表移除</b>，
 * 只覆盖了「未注册」，而 spec 场景是
 * 「定义仅声明短期与工作记忆，而长期/情景能力<b>已注册</b>但未声明」。
 * 那才是「未启用的层」的真实形态 ——
 * 能力实现存在于进程中，只是本次装配没有声明它。
 *
 * <p><b>断言的三件事（缺一不可）</b>：
 * <ol>
 *   <li><b>无写入</b>：存储里没有任何记录；</li>
 *   <li><b>无召回</b>：召回结果为空；</li>
 *   <li><b>无提示词片段</b>：未声明的能力不贡献任何上下文注入。</li>
 * </ol>
 *
 * <p><b>结构性保证</b>：未声明时，读写入口<b>抛 {@link IllegalStateException}</b> ——
 * 不是「恰好没人调」，而是调用即失败。
 */
class UndeclaredMemoryLayerInertnessTest {

    /** 基准时刻。 */
    private static final Instant BASE = Instant.parse("2026-11-10T00:00:00Z");

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("未声明长期记忆时，写入入口不可用 —— 结构上不可能产生存储行为")
    void undeclaredLongTermCapabilityRefusesToWrite() {
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        // 能力已注册，但定义未声明它。
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                capability);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        assertThatThrownBy(() -> capability.remember("不应被写入的记忆"))
                .as("未声明的记忆层必须无任何读写入口可用")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("memory.longterm");
    }

    @Test
    @DisplayName("未声明长期记忆时，检索入口不可用")
    void undeclaredLongTermCapabilityRefusesToSearch() {
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                capability);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        assertThatThrownBy(() -> capability.search("记忆"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.forget("record-1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.consolidate(List.of("record-1")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("未声明情景记忆时，写入与召回入口不可用")
    void undeclaredEpisodicCapabilityRefusesReadWrite() {
        EpisodicMemoryCapability capability = episodicCapability(scopeOf("alice"));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                capability);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        assertThatThrownBy(() -> capability.append("不应被写入的情景"))
                .as("未声明的记忆层必须无任何读写入口可用")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("memory.episodic");
        assertThatThrownBy(() -> capability.recall("情景"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(capability::consolidate)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("未声明的记忆层不产生任何存储写入 —— 存储中无记录")
    void undeclaredMemoryLayersProduceNoStoredRecords() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        InMemoryEpisodicStore episodicStore = new InMemoryEpisodicStore(scopeOf("alice"));
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(longTermStore);
        EpisodicMemoryCapability episodic = episodicCapability(scopeOf("alice"));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                longTerm,
                episodic);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        // 先尝试写入 —— 写入必须失败。
        assertThatThrownBy(() -> longTerm.remember("不应被写入的记忆"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> episodic.append("不应被写入的情景"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(longTermStore.search("记忆", 10))
                .as("未声明的记忆层不得产生任何存储写入")
                .isEmpty();
        assertThat(episodicStore.all())
                .as("未声明的记忆层不得产生任何存储写入")
                .isEmpty();
    }

    @Test
    @DisplayName("未声明的记忆层召回结果为空")
    void undeclaredMemoryLayersRecallNothing() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        InMemoryEpisodicStore episodicStore = new InMemoryEpisodicStore(scopeOf("alice"));
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(longTermStore);
        EpisodicMemoryCapability episodic = episodicCapability(scopeOf("alice"));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                longTerm,
                episodic);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        // 先尝试召回 —— 召回必须失败。
        assertThatThrownBy(() -> longTerm.search("记忆"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> episodic.recall("情景"))
                .isInstanceOf(IllegalStateException.class);

        // 存储里即便有内容，召回路径也不可达。
        longTermStore.remember("预先写入的记忆");
        episodicStore.append("预先写入的情景");
        assertThat(longTermStore.search("记忆", 10)).hasSize(1);
        assertThat(episodicStore.recall("情景", 10)).hasSize(1);
    }

    @Test
    @DisplayName("未声明的记忆层不贡献任何提示词片段")
    void undeclaredMemoryLayersContributeNoPromptFragment() {
        LongTermMemoryCapability longTerm =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        EpisodicMemoryCapability episodic = episodicCapability(scopeOf("alice"));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                longTerm,
                episodic);
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        assertThat(fixture.longTermOrEpisodicFragments())
                .as("未声明的能力不得产生任何上下文注入")
                .isEmpty();
    }

    @Test
    @DisplayName("反证：声明了该记忆层后，读写入口才可用")
    void declaredMemoryLayerBecomesUsable() {
        LongTermMemoryCapability capability =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                capability);

        // 未声明前不可用。
        fixture.assemble(spec("memory.shortterm", "memory.working"));
        assertThatThrownBy(() -> capability.remember("记忆")).isInstanceOf(IllegalStateException.class);

        // 声明后可用 —— 这条断言证明上一条不是「能力坏了」。
        fixture.assemble(spec("memory.longterm"));
        assertThat(capability.remember("记忆")).isNotNull();
        assertThat(capability.search("记忆")).hasSize(1);
    }

    @Test
    @DisplayName("反证：移除记忆层后读写入口不可用 —— 该测试确实在测被测对象")
    void removingMemoryLayerMakesReadWriteUnavailable() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        LongTermMemoryCapability capability = new LongTermMemoryCapability(longTermStore);
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                capability);

        // 声明并写入 —— 先建立「已启用」的事实。
        fixture.assemble(spec("memory.longterm"));
        capability.remember("已启用的记忆");

        // 移除该能力（定义不再声明它）—— 入口必须失效。
        fixture.assemble(spec("memory.shortterm", "memory.working"));
        assertThatThrownBy(() -> capability.remember("不应被写入"))
                .as("移除记忆层后不得再产生任何读写行为")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("回归：先声明后移除 —— 第二次装配未声明时记忆层必须不可用")
    void declaringThenRemovingMemoryLayerMakesItUnavailable() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(longTermStore);
        MemoryFixture fixture = new MemoryFixture(
                new ShortTermMemoryCapability(),
                new WorkingMemoryCapability(),
                longTerm);

        // 第一次装配声明了长期记忆 —— 建立「已启用」的事实。
        fixture.assemble(spec("memory.longterm"));
        assertThat(longTerm.remember("第一次装配写入的记忆")).isNotNull();

        // 第二次装配未声明它 —— 装配态必须被刷新，
        // 不得跨装配残留（能力实例长期存活）。
        fixture.assemble(spec("memory.shortterm", "memory.working"));

        assertThat(longTerm.assembled())
                .as("第二次装配未声明长期记忆 —— 不得保留上一次的装配态")
                .isFalse();
        assertThatThrownBy(() -> longTerm.remember("不应被写入的记忆"))
                .as("先声明后移除的形态下也不得产生任何读写行为")
                .isInstanceOf(IllegalStateException.class);
        assertThat(longTermStore.search("记忆", 10))
                .as("先声明后移除的形态下不得产生新的存储写入")
                .hasSize(1);
    }

    /** 构造固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }

    /** 构造情景记忆能力。 */
    private static EpisodicMemoryCapability episodicCapability(ScopeResolver resolver) {
        Clock clock = Clock.fixed(BASE, ZoneOffset.UTC);
        return new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock),
                new io.github.itaudio.agentplatform.core.memory.episodic.DecayPolicy(
                        Duration.ofHours(24), 0.1d),
                new io.github.itaudio.agentplatform.core.memory.episodic.ConsolidationService(0.5d, clock),
                clock);
    }

    /** 记忆能力的装配夹具。 */
    private static final class MemoryFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        MemoryFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
            HarnessAgentFacade.create((HarnessAgentBuilder) assembly.builder());
        }

        /** 返回记忆能力贡献的片段（排除注册表注入的基础提示词片段）。 */
        List<PromptFragment> memoryFragments() {
            return fragments.stream()
                    .filter(fragment -> fragment.priority() != PromptPriority.BASE)
                    .toList();
        }

        /**
         * 返回<b>长期记忆与情景记忆</b>贡献的片段。
         *
         * <p>按<b>内容</b>而非优先级过滤：工作记忆与情景记忆都贡献
         * {@code WORKING_MEMORY} 优先级的片段，按优先级过滤分不出两者。
         */
        List<PromptFragment> longTermOrEpisodicFragments() {
            return fragments.stream()
                    .filter(fragment -> fragment.priority() != PromptPriority.BASE)
                    .filter(fragment -> fragment.content().contains("长期记忆")
                            || fragment.content().contains("情景记忆"))
                    .toList();
        }
    }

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
        public io.github.itaudio.agentplatform.spi.capability.CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore snapshotStore() {
            return io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore.noop();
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
