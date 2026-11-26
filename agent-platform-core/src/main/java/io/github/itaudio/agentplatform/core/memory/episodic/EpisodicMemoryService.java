package io.github.itaudio.agentplatform.core.memory.episodic;

import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 情景记忆的召回服务 —— 把<b>衰减</b>与<b>归档</b>组合成完整的召回语义（R-T5-3）。
 *
 * <p><b>为什么需要它</b>：衰减（{@link DecayPolicy}）与归并
 * （{@link ConsolidationService}）都是平台策略，作用于存储返回的记录。
 * 但「召回」还需要一件它们各自不做的事：把过期的情景<b>归档</b> ——
 * 退出活跃召回集，但保留记录可追溯（spec 要求）。
 * 本服务就是这条链路的落点。
 *
 * <p><b>职责边界</b>：
 * <ul>
 *   <li>存储层负责：存取与原始权重；</li>
 *   <li>本服务负责：施加衰减、归档过期项；</li>
 *   <li>{@link ConsolidationService} 负责：合并相近重复。</li>
 * </ul>
 */
public final class EpisodicMemoryService {

    /** 情景存储。 */
    private final EpisodicStore store;

    /** 衰减策略。 */
    private final DecayPolicy decayPolicy;

    /** 归并策略。 */
    private final ConsolidationService consolidationService;

    /** 时钟 —— 决定评估时刻。 */
    private final Clock clock;

    /**
     * 创建情景记忆服务。
     *
     * @param store                情景存储；不可为 {@code null}
     * @param decayPolicy          衰减策略；不可为 {@code null}
     * @param consolidationService 归并策略；不可为 {@code null}
     * @param clock                时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public EpisodicMemoryService(
            EpisodicStore store,
            DecayPolicy decayPolicy,
            ConsolidationService consolidationService,
            Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("情景存储不能为空");
        }
        if (decayPolicy == null) {
            throw new IllegalArgumentException("衰减策略不能为空");
        }
        if (consolidationService == null) {
            throw new IllegalArgumentException("归并策略不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.store = store;
        this.decayPolicy = decayPolicy;
        this.consolidationService = consolidationService;
        this.clock = clock;
    }

    /**
     * 召回情景记忆 —— 施加衰减后只返回仍然活跃的情景。
     *
     * <p><b>陈旧记忆退出召回</b>：权重低于 {@code minWeight} 的情景
     * 不出现在返回结果中，并被归档（内容保留可追溯）。
     *
     * @param query 检索词；不可为空白
     * @param topK  返回条数上限；必须为正整数
     * @return 仍活跃的情景，按衰减后权重降序
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public List<Episode> recall(String query, int topK) {
        List<Episode> candidates = store.recall(query, Math.max(topK, 1));
        Instant now = Instant.now(clock);
        List<Episode> active = new ArrayList<>();
        for (Episode episode : candidates) {
            if (decayPolicy.isStale(episode.createdAt(), now)) {
                // 退出活跃召回集，但保留归档记录 —— 归档不等于删除。
                store.archive(episode.id());
                continue;
            }
            active.add(withDecayedWeight(episode, now));
        }
        active.sort((left, right) -> Double.compare(right.weight(), left.weight()));
        return List.copyOf(active.subList(0, Math.min(topK, active.size())));
    }

    /**
     * 列出全部活跃情景 —— 施加衰减后返回。
     *
     * @return 仍活跃的情景列表
     */
    public List<Episode> active() {
        Instant now = Instant.now(clock);
        List<Episode> active = new ArrayList<>();
        for (Episode episode : store.all()) {
            if (decayPolicy.isStale(episode.createdAt(), now)) {
                store.archive(episode.id());
                continue;
            }
            active.add(withDecayedWeight(episode, now));
        }
        return List.copyOf(active);
    }

    /**
     * 执行归并 —— 合并相近重复的情景。
     *
     * @return 归并产生的情景列表
     */
    public List<Episode> consolidate() {
        return consolidationService.consolidateInStore(store);
    }

    /**
     * 返回施加衰减后的情景副本。
     *
     * @param episode 原始情景
     * @param now     评估时刻
     * @return 带衰减权重的情景副本
     */
    private Episode withDecayedWeight(Episode episode, Instant now) {
        double decayed = episode.weight() * decayPolicy.weightAt(episode.createdAt(), now);
        return new Episode(
                episode.id(),
                episode.tenantId(),
                episode.ownerKey(),
                episode.content(),
                decayed,
                episode.createdAt(),
                episode.archived());
    }
}
