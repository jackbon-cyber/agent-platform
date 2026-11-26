package io.github.itaudio.agentplatform.spi.skill;

import java.time.Instant;

/**
 * 技能的使用统计 —— 调用次数与最近使用时间。
 *
 * <p><b>为什么是契约的一部分</b>：spec 要求
 * 「平台 SHALL 记录技能被实际调用的<b>次数</b>与<b>最近使用时间</b>」，
 * 且「未被长期使用的技能 SHALL 能被<b>识别</b>」。
 * 若统计只是某个实现类的私有字段，
 * 面向契约编程的调用方就拿不到「哪些技能该下线了」这一结论 ——
 * 「识别」便只剩一句自述。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param skillId       技能标识；不可为空白
 * @param invocationCount 调用次数；不得为负
 * @param lastUsedAt    最近一次使用时间；可为空串表示<b>从未被使用</b>
 */
public record SkillUsage(String skillId, long invocationCount, Instant lastUsedAt) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SkillUsage {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        if (invocationCount < 0L) {
            throw new IllegalArgumentException("调用次数不能为负数");
        }
        skillId = skillId.trim();
    }

    /**
     * 返回该技能是否<b>从未被使用</b>。
     *
     * @return 从未被使用返回 {@code true}
     */
    public boolean neverUsed() {
        return lastUsedAt == null;
    }
}
