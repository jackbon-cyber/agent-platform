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
 * 情景记忆契约的语义守护（R-T5-1、R-T5-3）。
 *
 * <p><b>核心断言</b>：存储层只负责存取与<b>原始权重</b>，
 * 不做衰减、不做归并；作用域过滤由存储层保证。
 */
class EpisodicStoreContractTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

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
    @DisplayName("5.3 契约签名不含作用域过滤参数")
    void storeContractMustNotExposeScopeFilterParameters() {
        assertNoScopeParameters(EpisodicStore.class);
    }

    @Test
    @DisplayName("5.3 未传过滤条件时，召回只返回当前归属主体的情景")
    void recallWithoutAnyFilterReturnsOnlyCurrentOwnerEpisodes() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        store.append("alice 完成了登录功能");
        resolver.switchTo("tenant-a", "bob");
        store.append("bob 完成了搜索功能");

        List<Episode> hits = store.recall("完成了", 10);

        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).ownerKey()).isEqualTo("bob");
    }

    @Test
    @DisplayName("5.3 跨租户隔离 —— 作用域的两个维度都要过滤")
    void crossTenantEpisodesAreInvisible() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        store.append("共享关键词的情景");
        resolver.switchTo("tenant-b", "alice");

        assertThat(store.recall("共享", 10)).isEmpty();
        assertThat(store.all()).isEmpty();
    }

    @Test
    @DisplayName("5.3 归档后退出活跃召回集，但内容保留可追溯")
    void archivedEpisodeLeavesRecallButRemainsTraceable() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode episode = store.append("一次重要的会议");
        assertThat(store.archive(episode.id())).isTrue();

        assertThat(store.recall("会议", 10))
                .as("归档后退出活跃召回集")
                .isEmpty();
        assertThat(store.all())
                .as("归档后不在活跃列表中")
                .isEmpty();
        assertThat(store.archived())
                .as("归档记录仍在，内容可追溯")
                .hasSize(1);
        assertThat(store.archived().get(0).content()).isEqualTo("一次重要的会议");
    }

    @Test
    @DisplayName("5.3 归档只影响当前作用域 —— 不得归档别的主体的情景")
    void archiveIsScopeConstrained() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode aliceEpisode = store.append("alice 的情景");
        resolver.switchTo("tenant-a", "bob");

        assertThat(store.archive(aliceEpisode.id())).isFalse();

        resolver.switchTo("tenant-a", "alice");
        assertThat(store.recall("情景", 10)).hasSize(1);
    }

    @Test
    @DisplayName("5.3 存储层只保留原始权重 —— 衰减是平台策略，不是存储职责")
    void storeRetainsRawWeightWithoutDecay() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        Clock clock = Clock.fixed(Instant.parse("2020-01-01T00:00:00Z"), ZoneOffset.UTC);
        EpisodicStore store = new InMemoryEpisodicStore(resolver, clock);

        Episode episode = store.append("很久以前的情景", 0.9d);

        assertThat(episode.weight())
                .as("存储层原样保留写入时的权重，不自行衰减")
                .isEqualTo(0.9d);
        assertThat(store.recall("情景", 10))
                .as("存储层不因时间久远而自行把情景移出召回 —— 那是 DecayPolicy 的职责")
                .hasSize(1);
    }

    @Test
    @DisplayName("5.3 追加的情景带当前作用域的归属信息")
    void appendedEpisodeCarriesScopeInformation() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        Episode episode = store.append("一条情景");

        assertThat(episode.tenantId()).isEqualTo("tenant-a");
        assertThat(episode.ownerKey()).isEqualTo("alice");
        assertThat(episode.archived()).isFalse();
    }

    @Test
    @DisplayName("5.3 参数非法时拒绝")
    void appendAndRecallRejectInvalidArguments() {
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-a", "alice");
        EpisodicStore store = new InMemoryEpisodicStore(resolver, FIXED_CLOCK);

        assertThatThrownBy(() -> store.append(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recall("", 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.recall("情景", -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.archive(" ")).isInstanceOf(IllegalArgumentException.class);
    }
}
