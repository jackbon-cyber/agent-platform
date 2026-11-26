package io.github.itaudio.agentplatform.core.memory.episodic;

import java.time.Duration;
import java.time.Instant;

/**
 * 情景记忆的时间衰减策略（R-T5-3）。
 *
 * <p><b>为什么衰减是平台策略而不是存储职责</b>：衰减是「什么算陈旧」的业务判断，
 * 属于平台语义。mem0 这类外部记忆服务有自己的检索排序，
 * 若把衰减写进 {@code EpisodicStore} 契约，就得要求每个存储实现各自的衰减算法 ——
 * 衰减语义会随存储漂移。把它留在 core，衰减口径对所有存储<b>一致</b>。
 *
 * <p><b>公式</b>：{@code w(t) = w₀ · 0.5 ^ (elapsed / halfLife)}
 * <ul>
 *   <li>{@code w₀} —— 情景的原始权重；</li>
 *   <li>{@code elapsed} —— 距发生时刻的时长；</li>
 *   <li>{@code halfLife} —— 半衰期：经过它，权重减半。</li>
 * </ul>
 *
 * <p><b>低于 {@code minWeight} 的处置</b>：移出<b>活跃召回集</b>，
 * 但<b>保留归档记录</b>（spec 要求归档可追溯）——
 * 归档不等于删除，见 {@link EpisodicMemoryService}。
 */
public record DecayPolicy(Duration halfLife, double minWeight) {

    /**
     * 规范化构造：校验半衰期与阈值。
     *
     * @throws IllegalArgumentException 半衰期非正、阈值越界时抛出
     */
    public DecayPolicy {
        if (halfLife == null || halfLife.isZero() || halfLife.isNegative()) {
            throw new IllegalArgumentException("半衰期必须为正时长");
        }
        if (minWeight < 0.0d || minWeight > 1.0d || Double.isNaN(minWeight)) {
            throw new IllegalArgumentException("最小权重必须为 0 到 1 之间的数值，实际为: " + minWeight);
        }
    }

    /**
     * 返回给定时刻的情景权重。
     *
     * <p><b>不传 {@code now}</b> 的重载用系统时钟；测试中应显式传入 {@code now}，
     * 使断言不依赖挂钟。
     *
     * @param createdAt 情景发生时刻；不可为 {@code null}
     * @param now       评估时刻；不可为 {@code null}
     * @return 衰减后的权重，取值区间 {@code [0, w₀]}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public double weightAt(Instant createdAt, Instant now) {
        if (createdAt == null) {
            throw new IllegalArgumentException("发生时间不能为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("评估时间不能为空");
        }
        // 未来发生的情景不衰减 —— 挂钟漂移或时钟源不一致时，
        // 负的 elapsed 会让权重 > 1，那不是「更新的记忆」，而是数据错误。
        if (!now.isAfter(createdAt)) {
            return 1.0d;
        }
        double elapsedHours = Duration.between(createdAt, now).toMillis() / 3_600_000.0d;
        double halfLifeHours = halfLife.toMillis() / 3_600_000.0d;
        double exponent = elapsedHours / halfLifeHours;
        return Math.pow(0.5d, exponent);
    }

    /**
     * 判断给定时刻的情景是否已退出活跃召回集。
     *
     * @param createdAt 情景发生时刻；不可为 {@code null}
     * @param now       评估时刻；不可为 {@code null}
     * @return 权重是否已低于阈值
     */
    public boolean isStale(Instant createdAt, Instant now) {
        return weightAt(createdAt, now) < minWeight;
    }
}
