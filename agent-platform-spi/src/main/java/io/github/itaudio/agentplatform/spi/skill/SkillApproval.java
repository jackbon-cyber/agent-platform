package io.github.itaudio.agentplatform.spi.skill;

import java.time.Instant;

/**
 * 技能晋升的人工审批记录。
 *
 * <p><b>审批人与时间是契约的一部分</b>：spec 要求
 * 「审批结论 SHALL 被记录，包含<b>审批人与时间</b>」，
 * 审批通过后生效与审批拒绝后不生效两种场景都要留下可回溯的痕迹。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 时间用 {@link Instant}，不出现任何工作流引擎或审计框架的类型。
 *
 * @param approver 审批人标识；不可为空白
 * @param decision 审批结论；{@code true} 表示通过（可晋升），{@code false} 表示拒绝
 * @param decidedAt 审批时间；不可为 {@code null}
 * @param comment  审批备注；可为空串
 */
public record SkillApproval(String approver, boolean decision, Instant decidedAt, String comment) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    public SkillApproval {
        if (approver == null || approver.isBlank()) {
            throw new IllegalArgumentException("审批人不能为空");
        }
        if (decidedAt == null) {
            throw new IllegalArgumentException("审批时间不能为空");
        }
        approver = approver.trim();
        comment = comment == null ? "" : comment.trim();
    }

    /**
     * 构造一个「审批通过」的记录。
     *
     * @param approver  审批人标识；不可为空白
     * @param decidedAt 审批时间；不可为 {@code null}
     * @param comment   审批备注；可为空串
     * @return 审批记录
     */
    public static SkillApproval approve(String approver, Instant decidedAt, String comment) {
        return new SkillApproval(approver, true, decidedAt, comment);
    }

    /**
     * 构造一个「审批拒绝」的记录。
     *
     * @param approver  审批人标识；不可为空白
     * @param decidedAt 审批时间；不可为 {@code null}
     * @param comment   拒绝原因；可为空串
     * @return 审批记录
     */
    public static SkillApproval reject(String approver, Instant decidedAt, String comment) {
        return new SkillApproval(approver, false, decidedAt, comment);
    }
}
