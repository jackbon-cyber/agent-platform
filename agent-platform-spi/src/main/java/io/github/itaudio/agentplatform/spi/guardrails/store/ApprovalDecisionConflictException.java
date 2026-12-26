package io.github.itaudio.agentplatform.spi.guardrails.store;

/**
 * 审批决定冲突 —— 记录已被他人决定。
 *
 * <p><b>必须抛出而不是覆盖</b>：两个人同时审批时，
 * 后到者若静默覆盖，就会留下「决定人是谁」的歧义，
 * 而审计恰恰要回答这个问题。
 */
public class ApprovalDecisionConflictException extends RuntimeException {

    /** 审批单标识。 */
    private final String approvalId;

    /**
     * 构造冲突异常。
     *
     * @param approvalId 审批单标识
     * @param message    说明
     */
    public ApprovalDecisionConflictException(String approvalId, String message) {
        super(message);
        this.approvalId = approvalId;
    }

    /**
     * 审批单标识。
     *
     * @return 审批单标识
     */
    public String approvalId() {
        return approvalId;
    }
}
