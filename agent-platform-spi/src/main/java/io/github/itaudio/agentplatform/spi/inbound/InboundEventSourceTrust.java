package io.github.itaudio.agentplatform.spi.inbound;

/**
 * 渠道事件来源可信度 —— 决定内容能否等同于用户直接指令。
 *
 * <p><b>为什么必须区分</b>：邮件、Webhook 与外部渠道内容可能携带提示词注入。
 * 它们可以触发任务，但 MUST NOT 被当成用户本人批准或用户直接命令。
 */
public enum InboundEventSourceTrust {

    /** 用户直接输入，可作为用户指令与插队依据。 */
    USER_DIRECT,

    /** 外部不可信内容（邮件、Webhook、检索结果等），只能作为待核验输入。 */
    UNTRUSTED_EXTERNAL,

    /** 其他 Agent 的协作消息，可信度低于用户本人。 */
    AGENT_PEER;

    /**
     * 是否构成用户本人的直接指令。
     *
     * @return 用户直接输入返回 {@code true}
     */
    public boolean isUserDirective() {
        return this == USER_DIRECT;
    }
}
