package io.github.itaudio.agentplatform.core.memory.episodic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 归并策略的行为守护（R-T5-3）。
 *
 * <p><b>核心断言</b>：归并后合并记录必须<b>保留全部原始内容</b> —— 信息不丢。
 */
class ConsolidationServiceTest {

    /** 固定时钟。 */
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    /** 固定作用域解析器。 */
    private static final ScopeResolver SCOPE = () -> new MemoryScope("tenant-1", "alice");

    @Test
    @DisplayName("5.3 归并后的内容包含全部原始内容 —— 信息不丢")
    void mergedContentPreservesAllOriginalContent() {
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);
        Episode first = episode("e-1", "会议讨论了发布计划");
        Episode second = episode("e-2", "会议讨论了发布计划");
        Episode third = episode("e-3", "会议讨论了发布计划，并补充了回滚预案");

        Episode merged = service.consolidate(List.of(first, second, third));

        assertThat(merged.content())
                .as("合并内容必须逐字包含每一条原始内容")
                .contains("会议讨论了发布计划")
                .contains("会议讨论了发布计划，并补充了回滚预案");
        assertThat(merged.content().split("\n"))
                .as("三条原始内容各占一行，不得互相覆盖")
                .hasSize(3);
    }

    @Test
    @DisplayName("5.3 归并不丢权重 —— 取最高权重")
    void mergedWeightIsTheMaximumOfOriginals() {
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        Episode merged = service.consolidate(
                List.of(episode("e-1", "同一件事", 0.3d), episode("e-2", "同一件事", 0.9d)));

        assertThat(merged.weight()).isEqualTo(0.9d);
    }

    @Test
    @DisplayName("5.3 相近重复被识别为相似")
    void similarEpisodesAreDetected() {
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        assertThat(service.isSimilar(
                        episode("e-1", "项目 Alpha 已经完成需求评审"),
                        episode("e-2", "项目 Alpha 已经完成需求评审")))
                .isTrue();
    }

    @Test
    @DisplayName("5.3 内容迥异不算相似")
    void unrelatedEpisodesAreNotSimilar() {
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        assertThat(service.isSimilar(
                        episode("e-1", "项目 Alpha 已经完成需求评审"),
                        episode("e-2", "今天中午吃了牛肉面")))
                .isFalse();
    }

    @Test
    @DisplayName("5.3 在存储中归并 —— 相近重复合并且原始记录归档可追溯")
    void consolidateInStoreMergesDuplicatesAndArchivesOriginals() {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(SCOPE, FIXED_CLOCK);
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        store.append("项目 Alpha 已经完成需求评审");
        store.append("项目 Alpha 已经完成需求评审");
        store.append("今天中午吃了牛肉面");

        List<Episode> consolidated = service.consolidateInStore(store);

        assertThat(consolidated)
                .as("两组中只有相近重复的那组被归并")
                .hasSize(1);
        assertThat(store.all())
                .as("归并后活跃集只剩合并记录与不相关的那条")
                .hasSize(2);
        assertThat(store.archived())
                .as("被替代的原始记录归档而非删除 —— 内容可追溯")
                .hasSize(2);
        assertThat(store.archived())
                .allMatch(episode -> episode.content().contains("项目 Alpha 已经完成需求评审"));
    }

    @Test
    @DisplayName("5.3 归并后的合并记录仍含全部原始内容")
    void consolidatedRecordInStoreKeepsAllOriginalContent() {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(SCOPE, FIXED_CLOCK);
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        store.append("风险提示：数据库连接池可能耗尽");
        store.append("风险提示：数据库连接池可能耗尽");

        service.consolidateInStore(store);

        List<Episode> active = store.all();
        assertThat(active).hasSize(1);
        assertThat(active.get(0).content())
                .as("合并记录的每一行都是一条原始内容，信息不丢")
                .hasSizeGreaterThan(0)
                .contains("风险提示：数据库连接池可能耗尽");
        assertThat(active.get(0).content().split("\n")).hasSize(2);
    }

    @Test
    @DisplayName("5.3 没有相近重复时不做任何事")
    void noSimilarEpisodesMeansNoConsolidation() {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(SCOPE, FIXED_CLOCK);
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        store.append("项目 Alpha 已经完成需求评审");
        store.append("今天中午吃了牛肉面");

        List<Episode> consolidated = service.consolidateInStore(store);

        assertThat(consolidated).isEmpty();
        assertThat(store.all()).hasSize(2);
        assertThat(store.archived()).isEmpty();
    }

    @Test
    @DisplayName("5.3 非法参数立即拒绝")
    void rejectsInvalidArguments() {
        ConsolidationService service = new ConsolidationService(0.5d, FIXED_CLOCK);

        assertThatThrownBy(() -> service.consolidate(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.consolidate(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.consolidateInStore(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConsolidationService(0.0d, FIXED_CLOCK))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConsolidationService(1.5d, FIXED_CLOCK))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 构造一条情景。 */
    private static Episode episode(String id, String content) {
        return episode(id, content, 1.0d);
    }

    /** 构造一条带权重的情景。 */
    private static Episode episode(String id, String content, double weight) {
        return new Episode(id, "tenant-1", "alice", content, weight, Instant.parse("2026-11-10T00:00:00Z"), false);
    }
}
