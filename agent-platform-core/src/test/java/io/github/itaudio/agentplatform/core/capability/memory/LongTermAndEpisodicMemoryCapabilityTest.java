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
import io.github.itaudio.agentplatform.spi.capability.InMemoryTaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 长期记忆与情景记忆能力的<b>被测对象</b>行为守护。
 *
 * <p><b>关键约束（Task 4 的教训）</b>：本测试类断言的读写<b>一律经能力自身</b>
 * （{@link LongTermMemoryCapability#remember(String)} /
 * {@link LongTermMemoryCapability#search(String)} /
 * {@link EpisodicMemoryCapability#append(String)} /
 * {@link EpisodicMemoryCapability#recall(String)}），
 * <b>不</b>绕到存储实现去测 —— 否则测的是邻居，不是能力。
 *
 * <p><b>反证测试</b>：能力未注册时，其提示词贡献不存在。
 *
 * <p>覆盖：5.1（作用域强制过滤）、5.3（衰减退出召回、归并不丢信息），
 * 以及跨记忆类型的隔离（清理工作记忆不影响长期/情景记忆）。
 */
class LongTermAndEpisodicMemoryCapabilityTest {

    /** 基准时刻。 */
    private static final Instant BASE = Instant.parse("2026-11-10T00:00:00Z");

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 长期记忆：经能力自身的读写入口 ------------------------------------------------

    @Test
    @DisplayName("5.1 长期记忆经能力自身写入并可检索 —— 能力是入口，不是转发器")
    void longTermMemoryIsWrittenAndReadThroughTheCapability() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        capability.remember("项目 Alpha 使用 PostgreSQL");

        assertThat(capability.search("PostgreSQL"))
                .as("写入的记忆必须经能力自身的检索入口读回")
                .hasSize(1);
        assertThat(capability.search("PostgreSQL").get(0).content())
                .isEqualTo("项目 Alpha 使用 PostgreSQL");
    }

    @Test
    @DisplayName("5.1 检索未传任何过滤条件时，只返回当前归属主体的记录")
    void longTermSearchWithoutFilterReturnsOnlyCurrentOwnerRecords() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(resolver));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        capability.remember("alice 的项目进展");
        resolver.switchTo("tenant-1", "bob");
        capability.remember("bob 的项目进展");

        List<MemoryRecord> hits = capability.search("项目进展");

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).ownerKey()).isEqualTo("bob");
    }

    @Test
    @DisplayName("5.1 遗忘只影响当前作用域的记录")
    void longTermForgetIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(resolver));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        MemoryRecord aliceRecord = capability.remember("alice 的记录");
        resolver.switchTo("tenant-1", "bob");

        assertThat(capability.forget(aliceRecord.id()))
                .as("不得遗忘别的主体的记录")
                .isFalse();
        resolver.switchTo("tenant-1", "alice");
        assertThat(capability.search("记录")).hasSize(1);
    }

    @Test
    @DisplayName("5.1 归并后保留全部原始内容")
    void longTermConsolidationPreservesContent() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        MemoryRecord first = capability.remember("第一段：需求评审");
        MemoryRecord second = capability.remember("第二段：技术方案");

        MemoryRecord merged = capability.consolidate(List.of(first.id(), second.id())).orElseThrow();

        assertThat(merged.content())
                .contains("第一段：需求评审")
                .contains("第二段：技术方案");
    }

    @Test
    @DisplayName("5.1 长期记忆贡献 LONG_TERM_MEMORY 优先级的提示词片段")
    void longTermMemoryContributesLongTermPriorityFragment() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));

        assertThat(fixture.memoryFragments())
                .as("长期记忆必须注入 PromptPriority.LONG_TERM_MEMORY")
                .isNotEmpty()
                .allMatch(fragment -> fragment.priority() == PromptPriority.LONG_TERM_MEMORY);
    }

    @Test
    @DisplayName("反证：能力未注册时，其提示词贡献不存在")
    void longTermMemoryContributesNothingWhenNotRegistered() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        // 注册表故意不注册该能力。
        MemoryFixture fixture = new MemoryFixture();

        fixture.assemble(spec());

        assertThat(fixture.memoryFragments())
                .as("移除能力后，提示词贡献确实消失")
                .isEmpty();
    }

    @Test
    @DisplayName("5.1 遗忘后的记录可经能力自身的归档入口追溯")
    void longTermArchivedRecordsAreTraceableThroughTheCapability() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        MemoryRecord record = capability.remember("待遗忘的记忆");
        capability.forget(record.id());

        assertThat(capability.archived(10))
                .as("归档追溯必须是能力自身的入口，而非具体实现类型的私有旁路")
                .hasSize(1);
        assertThat(capability.archived(10).get(0).content()).isEqualTo("待遗忘的记忆");
    }

    @Test
    @DisplayName("5.3 归档后的情景可经能力自身的归档入口追溯")
    void episodicArchivedRecordsAreTraceableThroughTheCapability() {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(scopeOf("alice"), Clock.fixed(BASE, ZoneOffset.UTC));
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                store,
                new DecayPolicy(Duration.ofHours(24), 0.1d),
                new ConsolidationService(0.5d, Clock.fixed(BASE, ZoneOffset.UTC)),
                Clock.fixed(BASE, ZoneOffset.UTC));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        Episode episode = capability.append("一次重要的会议");
        store.archive(episode.id());

        assertThat(capability.archived(10))
                .as("归档追溯必须是能力自身的入口")
                .hasSize(1);
        assertThat(capability.archived(10).get(0).content()).isEqualTo("一次重要的会议");
    }

    @Test
    @DisplayName("5.1 配置非法时被拒绝")
    void longTermMemoryRejectsInvalidConfiguration() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));

        assertThatThrownBy(() -> capability.validate(context(spec("memory.longterm", Map.of("topK", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("topK");
        assertThatThrownBy(() -> capability.validate(context(spec("memory.longterm", Map.of("store", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("store");
    }

    // ---- 情景记忆：经能力自身的读写入口 ------------------------------------------------

    @Test
    @DisplayName("5.3 情景记忆经能力自身写入并可召回")
    void episodicMemoryIsWrittenAndRecalledThroughTheCapability() {
        EpisodicMemoryCapability capability = episodicCapability(scopeOf("alice"), BASE);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        capability.append("今天完成了登录功能");

        assertThat(capability.recall("登录"))
                .as("写入的情景必须经能力自身的召回入口读回")
                .hasSize(1);
    }

    @Test
    @DisplayName("5.3 陈旧记忆退出召回 —— 超过阈值后不再被召回")
    void staleEpisodicMemoryLeavesTheRecallSet() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        // 24 小时半衰期，阈值 0.25 —— 三个半衰期（72 小时）后权重 0.125，低于阈值。
        DecayPolicy decayPolicy = new DecayPolicy(Duration.ofHours(24), 0.25d);
        // 可推进的时钟：情景在 BASE 时刻写入，随后时钟推进 72 小时。
        MutableClock clock = new MutableClock(BASE);
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock), decayPolicy,
                new ConsolidationService(0.5d, clock), clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        capability.append("很久以前的一次故障");
        clock.advance(Duration.ofHours(72));

        assertThat(capability.recall("故障"))
                .as("权重低于阈值的陈旧记忆必须退出召回集")
                .isEmpty();
    }

    @Test
    @DisplayName("5.3 归档不等于删除 —— 陈旧记忆的内容仍可追溯")
    void staleEpisodicMemoryIsArchivedNotDeleted() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        DecayPolicy decayPolicy = new DecayPolicy(Duration.ofHours(24), 0.25d);
        MutableClock clock = new MutableClock(BASE);
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(resolver, clock);
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                store, decayPolicy, new ConsolidationService(0.5d, clock), clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        capability.append("很久以前的一次故障");
        clock.advance(Duration.ofHours(72));
        capability.recall("故障");

        assertThat(store.archived())
                .as("陈旧记忆退出活跃召回集但保留归档记录 —— spec 要求归档可追溯")
                .hasSize(1);
        assertThat(store.archived().get(0).content()).isEqualTo("很久以前的一次故障");
    }

    @Test
    @DisplayName("5.3 归并后重复记录合并且信息不丢")
    void episodicConsolidationMergesDuplicatesWithoutLosingContent() {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(scopeOf("alice"), Clock.fixed(BASE, ZoneOffset.UTC));
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                store,
                new DecayPolicy(Duration.ofHours(24), 0.1d),
                new ConsolidationService(0.5d, Clock.fixed(BASE, ZoneOffset.UTC)),
                Clock.fixed(BASE, ZoneOffset.UTC));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        capability.append("风险提示：连接池可能耗尽");
        capability.append("风险提示：连接池可能耗尽");

        List<Episode> consolidated = capability.consolidate();

        assertThat(consolidated).hasSize(1);
        assertThat(consolidated.get(0).content())
                .as("合并记录必须保留全部原始内容")
                .contains("风险提示：连接池可能耗尽");
        assertThat(store.archived())
                .as("被替代的原始记录归档而非删除")
                .hasSize(2);
    }

    @Test
    @DisplayName("5.3 情景记忆召回未传过滤条件时，只返回当前归属主体的情景")
    void episodicRecallWithoutFilterReturnsOnlyCurrentOwnerEpisodes() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        EpisodicMemoryCapability capability = episodicCapability(resolver, BASE);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));
        capability.append("alice 完成的功能");
        resolver.switchTo("tenant-1", "bob");
        capability.append("bob 完成的功能");

        List<Episode> hits = capability.recall("功能");

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).ownerKey()).isEqualTo("bob");
    }

    @Test
    @DisplayName("5.3 情景记忆贡献提示词片段")
    void episodicMemoryContributesPromptFragment() {
        EpisodicMemoryCapability capability = episodicCapability(scopeOf("alice"), BASE);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic"));

        assertThat(fixture.memoryFragments()).isNotEmpty();
    }

    @Test
    @DisplayName("5.3 配置非法时被拒绝")
    void episodicMemoryRejectsInvalidConfiguration() {
        EpisodicMemoryCapability capability = episodicCapability(scopeOf("alice"), BASE);

        assertThatThrownBy(() -> capability.validate(context(spec("memory.episodic", Map.of("topK", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("topK");
        assertThatThrownBy(() -> capability.validate(context(spec("memory.episodic", Map.of("halfLifeHours", -1)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("halfLifeHours");
        assertThatThrownBy(() -> capability.validate(context(spec("memory.episodic", Map.of("minWeight", 2.0d)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("minWeight");
        assertThatThrownBy(() -> capability.validate(context(spec("memory.episodic", Map.of("store", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("store");
    }

    // ---- 配置键生效性守护（审查 Important 3）---------------------------------------------

    @Test
    @DisplayName("配置键生效性：memory.episodic 的 halfLifeHours 真正作用于衰减")
    void episodicHalfLifeHoursConfigurationTakesEffect() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        MutableClock clock = new MutableClock(BASE);
        // 构造时的默认半衰期是 24 小时 —— 与配置值刻意不同，
        // 这样断言才能区分「用了配置值」与「用了默认值」。
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock),
                new DecayPolicy(Duration.ofHours(24), 0.1d),
                new ConsolidationService(0.5d, clock),
                clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        // 配置半衰期为 1 小时。
        fixture.assemble(spec("memory.episodic", Map.of("halfLifeHours", 1)));

        assertThat(capability.decayPolicy().halfLife())
                .as("halfLifeHours 配置必须落到衰减策略上")
                .isEqualTo(Duration.ofHours(1));
    }

    @Test
    @DisplayName("配置键生效性：memory.episodic 的 minWeight 真正作用于衰减阈值")
    void episodicMinWeightConfigurationTakesEffect() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        MutableClock clock = new MutableClock(BASE);
        // 构造时的默认阈值是 0.1 —— 与配置值刻意不同。
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock),
                new DecayPolicy(Duration.ofHours(24), 0.1d),
                new ConsolidationService(0.5d, clock),
                clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.episodic", Map.of("minWeight", 0.75d)));

        assertThat(capability.decayPolicy().minWeight())
                .as("minWeight 配置必须落到衰减策略上")
                .isEqualTo(0.75d);
    }

    @Test
    @DisplayName("配置键生效性：配置的具体半衰期改变召回结果 —— 不是默认值")
    void episodicConfiguredHalfLifeChangesTheRecallOutcome() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        MutableClock clock = new MutableClock(BASE);
        EpisodicMemoryCapability capability = new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock),
                new DecayPolicy(Duration.ofHours(24), 0.25d),
                new ConsolidationService(0.5d, clock),
                clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        // 半衰期 1 小时、阈值 0.25 —— 2 小时后权重 0.25，不低于阈值（等于，仍活跃）。
        fixture.assemble(spec("memory.episodic", Map.of(
                "halfLifeHours", 1,
                "minWeight", 0.25d)));
        capability.append("一次故障复盘");
        clock.advance(Duration.ofHours(2));

        assertThat(capability.recall("故障"))
                .as("按配置的半衰期与阈值，此刻权重恰为 0.25，仍在活跃召回集内")
                .hasSize(1);
    }

    @Test
    @DisplayName("配置键生效性：memory.longterm 的 halfLifeHours / minWeight 真正作用于衰减")
    void longTermDecayConfigurationTakesEffect() {
        LongTermMemoryCapability capability = new LongTermMemoryCapability(
                new InMemoryLongTermStore(scopeOf("alice")), Clock.fixed(BASE, ZoneOffset.UTC));
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm", Map.of(
                "halfLifeHours", 12,
                "minWeight", 0.4d)));

        assertThat(capability.decayPolicy().halfLife())
                .as("halfLifeHours 配置必须落到长期记忆的衰减策略上")
                .isEqualTo(Duration.ofHours(12));
        assertThat(capability.decayPolicy().minWeight())
                .as("minWeight 配置必须落到长期记忆的衰减策略上")
                .isEqualTo(0.4d);
    }

    @Test
    @DisplayName("配置键生效性：memory.longterm 的半衰期决定陈旧记录是否退出召回")
    void longTermConfiguredHalfLifeChangesTheRecallOutcome() {
        MutableClock clock = new MutableClock(BASE);
        // 存储与能力共用同一个可推进时钟 —— 写入时刻与评估时刻都随它走。
        LongTermMemoryCapability capability = new LongTermMemoryCapability(
                new InMemoryLongTermStore(scopeOf("alice"), clock), clock);
        MemoryFixture fixture = new MemoryFixture(capability);

        // 半衰期 1 小时、阈值 0.5 —— 1 小时后权重 0.5（等于阈值，仍活跃）。
        fixture.assemble(spec("memory.longterm", Map.of(
                "halfLifeHours", 1,
                "minWeight", 0.5d)));
        capability.remember("一条长期记忆");
        clock.advance(Duration.ofHours(1));

        assertThat(capability.search("长期"))
                .as("按配置的半衰期与阈值，此刻权重恰为 0.5，仍在召回集内")
                .hasSize(1);

        // 再过 1 小时 —— 权重降到 0.25，低于阈值。
        clock.advance(Duration.ofHours(1));
        assertThat(capability.search("长期"))
                .as("权重低于配置阈值的记录必须退出召回集")
                .isEmpty();
    }

    // ---- 跨记忆类型的隔离 --------------------------------------------------------------

    @Test
    @DisplayName("清理工作记忆不影响长期记忆与情景记忆 —— 三者不共享状态")
    void clearingWorkingMemoryDoesNotAffectLongTermOrEpisodicMemory() {
        TaskMemoryStore taskStore = new InMemoryTaskMemoryStore();
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        EpisodicMemoryCapability episodic = episodicCapability(scopeOf("alice"), BASE);
        WorkingMemoryCapability working = new WorkingMemoryCapability(taskStore);
        MemoryFixture fixture = new MemoryFixture(longTerm, episodic, working);

        fixture.assemble(spec("memory.longterm", "memory.episodic", "memory.working"));
        longTerm.remember("长期记忆的内容");
        episodic.append("情景记忆的内容");
        working.port().write("task-1", "step", "drafting");

        working.port().clearTask("task-1");

        assertThat(working.port().read("task-1", "step")).isEmpty();
        assertThat(longTerm.search("长期"))
                .as("清理工作记忆不得影响长期记忆")
                .hasSize(1);
        assertThat(episodic.recall("情景"))
                .as("清理工作记忆不得影响情景记忆")
                .hasSize(1);
    }

    @Test
    @DisplayName("能力与端口是同一份数据 —— 能力写入的记忆经存储立即可读")
    void capabilityAndStoreShareTheSameData() {
        InMemoryLongTermStore store = new InMemoryLongTermStore(scopeOf("alice"));
        LongTermMemoryCapability capability = new LongTermMemoryCapability(store);
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.longterm"));
        capability.remember("经能力写入的记忆");

        assertThat(store.search("经能力写入", 10))
                .as("能力写入的记忆必须落在它持有的那份存储上")
                .hasSize(1);
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 可推进的时钟 —— 让「情景发生在过去、评估在现在」可断言。 */
    private static final class MutableClock extends Clock {

        private java.time.Instant current;

        private MutableClock(Instant current) {
            this.current = current;
        }

        private void advance(Duration amount) {
            current = current.plus(amount);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    /** 可切换当前作用域的解析器。 */
    private static final class MutableScopeResolver implements ScopeResolver {
        private MemoryScope scope;

        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }

    /** 构造固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }

    /** 构造情景记忆能力。 */
    private static EpisodicMemoryCapability episodicCapability(ScopeResolver resolver, Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(resolver, clock),
                new DecayPolicy(Duration.ofHours(24), 0.1d),
                new ConsolidationService(0.5d, clock),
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

    /** 构造一个带能力配置的定义。 */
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
