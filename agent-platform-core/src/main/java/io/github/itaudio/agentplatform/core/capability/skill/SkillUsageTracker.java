package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.spi.skill.SkillUsage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能使用统计服务 —— 记录调用次数与最近使用时间，识别长期未使用的技能。
 *
 * <p><b>为什么是 core 的平台语义</b>：spec 要求
 * 「平台 SHALL 记录技能被实际调用的<b>次数</b>与<b>最近使用时间</b>」，
 * 且「未被长期使用的技能 SHALL 能被<b>识别</b>」。
 * 「长期未使用」的判定口径是<b>平台口径</b>（阈值多长算长期），
 * 把它写进存储实现就得要求每个存储实现各自的判定算法 ——
 * 与 R-T5-3 对记忆层的同源裁决完全一致：存储只管存取，口径留在 core。
 *
 * <p><b>识别不等于下线</b>：本服务只<b>识别</b>出长期未使用的技能，
 * 下线动作由调用方经技能能力显式触发 ——
 * 「识别」与「下线」是两件事，混在一起会让下线变成副作用。
 */
public final class SkillUsageTracker {

    /** 技能标识 → 使用统计。 */
    private final Map<String, SkillUsage> usages = new LinkedHashMap<>();

    /** 时钟 —— 「最近使用时间」的来源。 */
    private final Clock clock;

    /**
     * 以给定时钟创建。
     *
     * @param clock 时钟；不可为 {@code null}
     * @throws IllegalArgumentException 时钟为 {@code null} 时抛出
     */
    public SkillUsageTracker(Clock clock) {
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.clock = clock;
    }

    /**
     * 记录一次技能调用 —— 调用次数加一，最近使用时间更新为此刻。
     *
     * <p><b>统计口径</b>：次数与最近使用时间都<b>真实更新</b> ——
     * 调用一次，次数就真的加一，最近使用时间就真的变成此刻。
     *
     * @param skillId 技能标识；不可为空白
     * @return 更新后的使用统计
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public SkillUsage recordUsage(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        Instant now = Instant.now(clock);
        SkillUsage updated;
        synchronized (usages) {
            SkillUsage previous = usages.get(skillId);
            long count = previous == null ? 1L : previous.invocationCount() + 1L;
            updated = new SkillUsage(skillId, count, now);
            usages.put(skillId, updated);
        }
        return updated;
    }

    /**
     * 返回某技能的使用统计。
     *
     * @param skillId 技能标识；不可为空白
     * @return 使用统计；从未被调用过时返回「次数 0 + 从未使用」的统计
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public SkillUsage usageOf(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        synchronized (usages) {
            SkillUsage usage = usages.get(skillId);
            if (usage == null) {
                return new SkillUsage(skillId, 0L, null);
            }
            return usage;
        }
    }

    /**
     * 返回全部使用统计。
     *
     * @return 使用统计的不可变副本
     */
    public List<SkillUsage> usages() {
        synchronized (usages) {
            return List.copyOf(new ArrayList<>(usages.values()));
        }
    }

    /**
     * 识别<b>长期未使用</b>的技能。
     *
     * <p><b>判定口径</b>：距今超过 {@code unusedThreshold} 的技能视为长期未使用。
     * <b>从未被使用</b>的技能（无最近使用时间）同样算长期未使用 ——
     * 它们的使用时长为无穷大，落在阈值之外。
     *
     * <p><b>为什么只看最近使用时间</b>：spec 的场景是
     * 「某技能在超过设定周期内未被调用 → 该技能可被识别为长期未使用」，
     * 判据是<b>未调用的时长</b>，不是调用次数的绝对值 ——
     * 一个调用过一万次但半年没动的技能，同样是长期未使用。
     *
     * @param skillIds       待判定的技能标识集合；不可为 {@code null}
     * @param unusedThreshold 长期未使用的判定阈值；不可为 {@code null}，且须为正
     * @return 长期未使用的技能标识列表（按传入顺序）
     * @throws IllegalArgumentException 参数为 {@code null} 或阈值非正时抛出
     */
    public List<String> identifyUnused(
            Iterable<String> skillIds, Duration unusedThreshold) {
        if (skillIds == null) {
            throw new IllegalArgumentException("技能标识集合不能为空");
        }
        if (unusedThreshold == null) {
            throw new IllegalArgumentException("长期未使用的判定阈值不能为空");
        }
        if (unusedThreshold.isZero() || unusedThreshold.isNegative()) {
            throw new IllegalArgumentException("长期未使用的判定阈值必须为正时长");
        }
        Instant threshold = Instant.now(clock).minus(unusedThreshold);
        List<String> unused = new ArrayList<>();
        for (String skillId : skillIds) {
            if (skillId == null || skillId.isBlank()) {
                continue;
            }
            SkillUsage usage = usageOf(skillId);
            // 从未使用 → 最近使用时间为空 → 长期未使用。
            // 否则以「最近使用时间早于阈值」判定。
            if (usage.lastUsedAt() == null || usage.lastUsedAt().isBefore(threshold)) {
                unused.add(skillId);
            }
        }
        return List.copyOf(unused);
    }

    /**
     * 移除某技能的使用统计 —— 技能下线后其统计随之清理。
     *
     * @param skillId 技能标识；不可为空白
     * @return 是否确实移除了该技能的统计
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public boolean remove(String skillId) {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        synchronized (usages) {
            return usages.remove(skillId) != null;
        }
    }
}
