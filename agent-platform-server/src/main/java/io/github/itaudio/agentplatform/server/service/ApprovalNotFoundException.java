package io.github.itaudio.agentplatform.server.service;

/**
 * 审批单不存在。
 *
 * <p><b>为什么单独一个异常类型</b>：
 * 「找不到审批单」与「参数写错了」在处置上完全不同 ——
 * 前者是调用方查错了对象（可能已过期被清理、或标识打错），
 * 后者是请求本身不合法。混在 {@link IllegalArgumentException} 里，
 * REST 层就只能给出一个笼统的 400，调用方无从判断该重试还是该改参数。
 */
public class ApprovalNotFoundException extends RuntimeException {

    /** 审批单标识。 */
    private final String approvalId;

    /**
     * 构造异常。
     *
     * @param approvalId 审批单标识
     */
    public ApprovalNotFoundException(String approvalId) {
        super("审批单不存在: " + approvalId);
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
