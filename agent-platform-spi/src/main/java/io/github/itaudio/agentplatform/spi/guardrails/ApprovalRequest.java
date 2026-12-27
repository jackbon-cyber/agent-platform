package io.github.itaudio.agentplatform.spi.guardrails;

import java.time.Instant;

/**
 * 审批单 —— 一个高危动作从请求到决定的完整记录。
 *
 * <p><b>决定不可逆</b>：一旦批准或拒绝，就不能改判。
 * 可改判的审批等于没有审批 —— 没人能据此判断某个动作是否真的被授权过。
 * 要改主意就重新申请，留下两条完整记录。
 *
 * <p><b>过期是算出来的，不是改出来的</b>：{@link #isExpired(Instant)} 依据期限与当前时刻判断。
 * 后台任务可能没跑；用当前时刻计算永远不会「忘记过期」。
 * 记录本身保持原样，审计仍能看到它曾经获批。
 *
 * @param approvalId    审批单标识
 * @param tenantId      租户标识
 * @param sessionId     会话标识
 * @param instructionId 指令标识
 * @param toolCallId    调用流水标识
 * @param toolId        工具标识
 * @param riskLevel     风险级别
 * @param requestedBy   请求人（Agent 或系统组件）
 * @param requestedAt   请求时刻
 * @param expiresAt     批准的有效期限
 * @param status        当前状态
 * @param decidedBy     决定人；未决定时为 {@code null}
 * @param decidedAt     决定时刻；未决定时为 {@code null}
 * @param decisionNote  决定说明
 */
public record ApprovalRequest(
        String approvalId,
        String tenantId,
        String sessionId,
        String instructionId,
        String toolCallId,
        String toolId,
        ToolRiskLevel riskLevel,
        String requestedBy,
        Instant requestedAt,
        Instant expiresAt,
        ApprovalStatus status,
        String decidedBy,
        Instant decidedAt,
        String decisionNote) {

    /**
     * 构造并校验审批单。
     *
     * @throws IllegalArgumentException 必填缺失、期限早于申请时刻、
     *                                  或已决定却缺少决定人/时刻时抛出
     */
    public ApprovalRequest {
        if (approvalId == null || approvalId.isBlank()) {
            throw new IllegalArgumentException("审批单标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("指令标识不能为空");
        }
        if (toolCallId == null || toolCallId.isBlank()) {
            throw new IllegalArgumentException("调用流水标识不能为空");
        }
        if (toolId == null || toolId.isBlank()) {
            throw new IllegalArgumentException("工具标识不能为空");
        }
        if (riskLevel == null) {
            throw new IllegalArgumentException("风险级别不能为空");
        }
        if (requestedBy == null || requestedBy.isBlank()) {
            throw new IllegalArgumentException("请求人不能为空");
        }
        if (requestedAt == null) {
            throw new IllegalArgumentException("请求时刻不能为空");
        }
        if (expiresAt == null) {
            throw new IllegalArgumentException("有效期限不能为空");
        }
        if (expiresAt.isBefore(requestedAt)) {
            throw new IllegalArgumentException(
                    "有效期限不得早于请求时刻: " + requestedAt + " -> " + expiresAt);
        }
        if (status == null) {
            throw new IllegalArgumentException("状态不能为空");
        }
        boolean decided = status != ApprovalStatus.PENDING;
        if (decided && (decidedBy == null || decidedBy.isBlank() || decidedAt == null)) {
            throw new IllegalArgumentException(
                    "已决定的审批单必须记录决定人与决定时刻");
        }
        if (!decided && (decidedBy != null || decidedAt != null)) {
            throw new IllegalArgumentException(
                    "待审批的审批单不得带有决定信息");
        }
    }

    /** Fail-Closed 超时系统决定人。 */
    public static final String EXPIRED_BY_SYSTEM = "system";

    /** Fail-Closed 超时决定说明。 */
    public static final String EXPIRED_NOTE = "超时未决，Fail-Closed 默认拒绝";

    /**
     * 是否已过有效期。
     *
     * @param now 当前时刻
     * @return 超过期限返回 {@code true}
     */
    public boolean isExpired(Instant now) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        return now.isAfter(expiresAt);
    }

    /**
     * 在给定时刻是否构成有效批准。
     *
     * <p>三者缺一不可：已批准、未过期、确有决定人。
     *
     * @param now 当前时刻
     * @return 有效返回 {@code true}
     */
    public boolean isEffectiveApproval(Instant now) {
        return status == ApprovalStatus.APPROVED && !isExpired(now);
    }

    /**
     * 批准。
     *
     * @param decidedBy 决定人
     * @param note      说明
     * @param at        决定时刻
     * @return 批准后的记录
     * @throws IllegalStateException 已有决定时抛出
     */
    public ApprovalRequest approve(String decidedBy, String note, Instant at) {
        return decide(ApprovalStatus.APPROVED, decidedBy, note, at);
    }

    /**
     * 超时未决（Fail-Closed 默认拒绝）。
     *
     * <p><b>为什么要记录为终态</b>：审计必须区分「人明确拒绝」与「无人响应而拒绝」，
     * 两者代表完全不同的责任归属。
     *
     * @param at 超时判定时刻
     * @return `EXPIRED` 终态审批单
     * @throws IllegalStateException 已有决定时抛出
     */
    public ApprovalRequest expire(Instant at) {
        return decide(ApprovalStatus.EXPIRED, EXPIRED_BY_SYSTEM, EXPIRED_NOTE, at);
    }

    /**
     * 拒绝。
     *
     * @param decidedBy 决定人
     * @param note      说明（拒绝必须说明理由）
     * @param at        决定时刻
     * @return 拒绝后的记录
     * @throws IllegalStateException    已有决定时抛出
     * @throws IllegalArgumentException 未说明理由时抛出
     */
    public ApprovalRequest reject(String decidedBy, String note, Instant at) {
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("拒绝必须说明理由");
        }
        return decide(ApprovalStatus.REJECTED, decidedBy, note, at);
    }

    /**
     * 作出决定（唯一入口）。
     *
     * @param target    目标状态
     * @param decidedBy 决定人
     * @param note      说明
     * @param at        决定时刻
     * @return 决定后的记录
     * @throws IllegalStateException 已有决定时抛出
     */
    private ApprovalRequest decide(
            ApprovalStatus target, String decidedBy, String note, Instant at) {
        if (status != ApprovalStatus.PENDING) {
            // 决定不可逆：要改主意必须重新申请。
            throw new IllegalStateException(
                    "审批单已有决定 " + status + "，不可改判为 " + target + "；请重新申请");
        }
        if (decidedBy == null || decidedBy.isBlank()) {
            throw new IllegalArgumentException("决定人不能为空");
        }
        if (at == null) {
            throw new IllegalArgumentException("决定时刻不能为空");
        }
        return new ApprovalRequest(
                approvalId, tenantId, sessionId, instructionId, toolCallId, toolId,
                riskLevel, requestedBy, requestedAt, expiresAt, target, decidedBy, at, note);
    }
}
