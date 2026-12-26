package io.github.itaudio.agentplatform.spi.guardrails;

/**
 * 工具风险级别 —— 决定一个动作能不能由模型独自决定。
 *
 * <p><b>级别是「后果的可逆性」的函数</b>，不是「工具的名字」：
 * 读一个文件与删一个文件都是文件操作，但前者可重来，后者不可。
 */
public enum ToolRiskLevel {

    /** 只读：无副作用，不需要审批。 */
    READ_ONLY,

    /** 需审批：有副作用但可补救，必须有人批准。 */
    REQUIRES_APPROVAL,

    /** 高危：不可撤销，即使批准也必须额外留痕。 */
    HIGH_RISK;

    /**
     * 是否需要人工审批。
     *
     * @return 除只读外都需要
     */
    public boolean requiresHumanApproval() {
        return this != READ_ONLY;
    }
}
