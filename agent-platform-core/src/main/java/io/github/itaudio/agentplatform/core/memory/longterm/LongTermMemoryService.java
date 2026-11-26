package io.github.itaudio.agentplatform.core.memory.longterm;

import io.github.itaudio.agentplatform.core.memory.episodic.DecayPolicy;
import io.github.itaudio.agentplatform.spi.memory.LongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 长期记忆的召回服务 —— 把<b>衰减</b>落到长期记忆上（R-T5-3）。
 *
 * <p><b>为什么长期记忆也要衰减</b>：长期记忆是「沉淀的稳定知识」，
 * 但「稳定」不等于「永不过期」——
 * 沉淀于半年前的知识，其可信度自然低于昨天的知识。
 * {@code halfLifeHours} 决定「经过多久权重减半」，
 * {@code minWeight} 决定「低于多少权重即退出活跃召回集」。
 *
 * <p><b>职责边界（与情景记忆同构）</b>：
 * <ul>
 *   <li>存储层负责：存取与原始权重；</li>
 *   <li>本服务负责：施加衰减、滤除陈旧项；</li>
 *   <li>作用域过滤仍由存储层强制（R-T5-1）—— 本服务不碰作用域。</li>
 * </ul>
 *
 * <p><b>为什么不用情景记忆的服务</b>：两者的契约类型不同
 * （{@link MemoryRecord} vs 情景记录），
 * 强行合并会让两个记忆层的语义互相污染。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台契约。
 */
public final class LongTermMemoryService {

    /** 长期记忆存储。 */
    private final LongTermStore store;

    /** 衰减策略。 */
    private final DecayPolicy decayPolicy;

    /** 时钟 —— 决定评估时刻。 */
    private final Clock clock;

    /**
     * 创建长期记忆服务。
     *
     * @param store       长期记忆存储；不可为 {@code null}
     * @param decayPolicy 衰减策略；不可为 {@code null}
     * @param clock       时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LongTermMemoryService(LongTermStore store, DecayPolicy decayPolicy, Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("长期记忆存储不能为空");
        }
        if (decayPolicy == null) {
            throw new IllegalArgumentException("衰减策略不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.store = store;
        this.decayPolicy = decayPolicy;
        this.clock = clock;
    }

    /**
     * 检索长期记忆 —— 施加衰减后只返回仍然活跃的记录。
     *
     * <p><b>陈旧记忆退出召回</b>：衰减后权重低于 {@code minWeight} 的记录
     * 不出现在返回结果中。
     *
     * @param query 检索词；不可为空白
     * @param topK  返回条数上限；必须为正整数
     * @return 仍活跃的记录，按衰减后权重降序
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public List<MemoryRecord> search(String query, int topK) {
        List<MemoryRecord> candidates = store.search(query, Math.max(topK, 1));
        Instant now = Instant.now(clock);
        List<MemoryRecord> active = new ArrayList<>();
        for (MemoryRecord record : candidates) {
            if (decayPolicy.isStale(record.createdAt(), now)) {
                // 退出活跃召回集。
                continue;
            }
            active.add(withDecayedWeight(record, now));
        }
        active.sort((left, right) -> Double.compare(right.weight(), left.weight()));
        return List.copyOf(active.subList(0, Math.min(topK, active.size())));
    }

    /**
     * 返回施加衰减后的记录副本。
     *
     * @param record 原始记录
     * @param now    评估时刻
     * @return 带衰减权重的记录副本
     */
    private MemoryRecord withDecayedWeight(MemoryRecord record, Instant now) {
        double decayed = record.weight() * decayPolicy.weightAt(record.createdAt(), now);
        return new MemoryRecord(
                record.id(),
                record.tenantId(),
                record.ownerKey(),
                record.content(),
                decayed,
                record.createdAt());
    }
}
