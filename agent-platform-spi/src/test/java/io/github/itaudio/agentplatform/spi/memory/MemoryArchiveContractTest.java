package io.github.itaudio.agentplatform.spi.memory;

import static io.github.itaudio.agentplatform.spi.memory.MemoryContractSignatures.assertNoScopeParameters;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 归档追溯的<b>契约级</b>语义守护（R-T5-1）。
 *
 * <p><b>关键点：变量声明为接口类型</b> —— {@link LongTermStore} / {@link EpisodicStore}，
 * 而不是具体实现类。
 * 审查指出「{@code archivedRecords()} 只是具体实现类型的方法，
 * 面向契约编程的调用方拿不到归档内容」——
 * 因此本测试必须经<b>接口</b>调用归档查询，否则它守护不到契约缺口。
 */
class MemoryArchiveContractTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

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

    @Test
    @DisplayName("5.1 长期记忆的归档查询在契约上可调用 —— 面向 LongTermStore 接口也能追溯")
    void longTermArchiveIsReachableThroughTheContract() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord record = store.remember("待遗忘的记忆");
        store.forget(record.id());

        List<MemoryRecord> archived = store.archived(10);

        assertThat(archived)
                .as("归档追溯必须是契约能力，而非具体实现类型的私有旁路")
                .hasSize(1);
        assertThat(archived.get(0).id()).isEqualTo(record.id());
        assertThat(archived.get(0).content()).isEqualTo("待遗忘的记忆");
    }

    @Test
    @DisplayName("5.1 归档查询不得引入作用域参数 —— R-T5-1 不因新增方法而松动")
    void archiveQueriesMustNotAcceptScopeParameters() throws NoSuchMethodException {
        assertNoScopeParameters(LongTermStore.class);
        assertNoScopeParameters(EpisodicStore.class);

        assertThat(LongTermStore.class.getMethod("archived", int.class).getParameterCount())
                .as("归档查询只接受条数上限")
                .isEqualTo(1);
        assertThat(EpisodicStore.class.getMethod("archived", int.class).getParameterCount())
                .as("归档查询只接受条数上限")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("5.1 归并后的原始记录同样可经契约追溯")
    void consolidatedOriginalsAreTraceableThroughTheContract() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord first = store.remember("第一段：需求评审");
        MemoryRecord second = store.remember("第二段：技术方案");
        store.consolidate(List.of(first.id(), second.id()));

        assertThat(store.archived(10))
                .as("归并不等于物理删除 —— 原始记录可经契约追溯")
                .extracting(MemoryRecord::content)
                .containsExactlyInAnyOrder("第一段：需求评审", "第二段：技术方案");
    }

    @Test
    @DisplayName("5.1 长期记忆归档查询受作用域约束 —— 读不到别的主体的归档")
    void longTermArchiveIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord aliceRecord = store.remember("alice 的记录");
        store.forget(aliceRecord.id());
        resolver.switchTo("tenant-a", "bob");

        assertThat(store.archived(10))
                .as("不得看到别的主体的归档记录")
                .isEmpty();
        resolver.switchTo("tenant-b", "alice");
        assertThat(store.archived(10))
                .as("跨租户也不可见")
                .isEmpty();
    }

    @Test
    @DisplayName("5.1 长期记忆归档查询尊重 topK 上限")
    void longTermArchiveRespectsTopK() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        LongTermStore store = new InMemoryLongTermStore(resolver, FIXED_CLOCK);

        MemoryRecord first = store.remember("第一条");
        MemoryRecord second = store.remember("第二条");
        store.forget(first.id());
        store.forget(second.id());

        assertThat(store.archived(1)).hasSize(1);
        assertThatThrownBy(() -> store.archived(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.3 情景记忆的归档查询在契约上可调用 —— 面向 EpisodicStore 接口也能追溯")
    void episodicArchiveIsReachableThroughTheContract() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode episode = store.append("一次重要的会议");
        store.archive(episode.id());

        List<Episode> archived = store.archived(10);

        assertThat(archived)
                .as("归档追溯必须是契约能力，而非具体实现类型的私有旁路")
                .hasSize(1);
        assertThat(archived.get(0).id()).isEqualTo(episode.id());
        assertThat(archived.get(0).content()).isEqualTo("一次重要的会议");
    }

    @Test
    @DisplayName("5.3 情景记忆归档查询受作用域约束")
    void episodicArchiveIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode aliceEpisode = store.append("alice 的情景");
        store.archive(aliceEpisode.id());
        resolver.switchTo("tenant-a", "bob");

        assertThat(store.archived(10)).isEmpty();
    }

    @Test
    @DisplayName("5.3 情景记忆归档查询尊重 topK 上限")
    void episodicArchiveRespectsTopK() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode first = store.append("第一条");
        Episode second = store.append("第二条");
        store.archive(first.id());
        store.archive(second.id());

        assertThat(store.archived(1)).hasSize(1);
        assertThatThrownBy(() -> store.archived(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
