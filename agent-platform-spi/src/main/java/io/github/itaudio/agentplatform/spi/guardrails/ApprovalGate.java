package io.github.itaudio.agentplatform.spi.guardrails;

import java.time.Instant;

/**
 * 执行门禁 —— 决定一个动作现在能不能放行。
 *
 * <p><b>它只回答一个问题</b>：是否已有<b>有效</b>批准。
 * 有效 = 已批准 且 未过期。缺任一条都不放行。
 *
 * <p><b>它不是幂等边界</b>：批准说的是「这件事该做」，不是「可以做两次」。
 * 门禁通过之后仍必须走幂等边界。
 */
public final class ApprovalGate {

    private ApprovalGate() {
    }

    /**
     * 放行判断。
     *
     * @param approval 审批记录；可为 {@code null}（表示没有申请过）
     * @param now      当前时刻
     * @return 放行返回 {@code true}
     */
    public static boolean allows(ApprovalRequest approval, Instant now) {
        if (approval == null) {
            // 没有审批记录：高危动作不得放行。
            return false;
        }
        return approval.isEffectiveApproval(now);
    }

    /**
     * 不放行的原因（可读，用于审计与提示）。
     *
     * @param approval 审批记录；可为 {@code null}
     * @param now      当前时刻
     * @return 原因；放行时为空字符串
     */
    public static String denialReason(ApprovalRequest approval, Instant now) {
        if (approval == null) {
            return "没有审批记录：高危动作必须先申请批准";
        }
        if (approval.status() == ApprovalStatus.REJECTED) {
            return "审批已被拒绝：" + approval.decisionNote();
        }
        if (approval.status() == ApprovalStatus.PENDING) {
            return "审批尚未决定";
        }
        if (approval.isExpired(now)) {
            return "批准已过期（期限 " + approval.expiresAt() + "），必须重新申请";
        }
        return "";
    }
}
