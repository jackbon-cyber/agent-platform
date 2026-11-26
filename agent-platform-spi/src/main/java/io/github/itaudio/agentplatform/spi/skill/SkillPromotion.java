package io.github.itaudio.agentplatform.spi.skill;

import java.time.Instant;

/**
 * 技能晋升记录 —— 一次晋升尝试的完整留痕。
 *
 * <p><b>记录必须包含四要素</b>：spec 要求
 * 「晋升 SHALL 记录<b>来源</b>、<b>扫描结论</b>与<b>时间</b>」，
 * 人工审批场景还要求「审批结论 SHALL 被记录，包含<b>审批人与时间</b>」。
 * 本 record 是这四类信息的<b>唯一载体</b> ——
 * 平台侧的晋升历史可经它完整回溯。
 *
 * <p><b>晋升未必成功</b>：扫描未通过、待审批、审批拒绝的候选
 * 也会留下晋升记录 —— 因为 spec 明确要求
 * 「记录中包含扫描未通过的结论」与「审批记录包含拒绝结论」。
 * 因此本 record 既记录「晋升了什么」，也记录「<b>为什么没晋升</b>」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param skillId     技能标识；不可为空白
 * @param source      来源标识；不可为空白 —— 记录「技能取自哪里」
 * @param status      晋升后的治理状态；不可为 {@code null}
 * @param scanResult  安全扫描结论；不可为 {@code null}
 * @param approval    人工审批记录；未经审批时为 {@code null}
 * @param promotedAt  晋升处理时间；不可为 {@code null}
 */
public record SkillPromotion(
        String skillId,
        String source,
        SkillCandidateStatus status,
        SkillScanResult scanResult,
        SkillApproval approval,
        Instant promotedAt) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    public SkillPromotion {
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("技能来源标识不能为空");
        }
        if (status == null) {
            throw new IllegalArgumentException("晋升后的治理状态不能为空");
        }
        if (scanResult == null) {
            throw new IllegalArgumentException("安全扫描结论不能为空");
        }
        if (promotedAt == null) {
            throw new IllegalArgumentException("晋升处理时间不能为空");
        }
        skillId = skillId.trim();
        source = source.trim();
    }

    /**
     * 判断本次处理是否<b>真的晋升</b>了技能。
     *
     * @return 晋升成功返回 {@code true}
     */
    public boolean promoted() {
        return status.promotable();
    }
}
