package io.github.itaudio.agentplatform.spi.execution;

/**
 * 消息的发送方类型。
 *
 * <p><b>为什么必须区分</b>：只存一坨字符串数组时，出问题根本查不动 ——
 * 分不清哪条是用户说的、哪条是模型编的、哪条是工具返回的。
 * 审计要的第一个答案就是「这话是谁说的」。
 */
public enum MessageSenderType {

    /** 用户。 */
    USER,

    /** 大模型。 */
    LLM,

    /** 工具。 */
    TOOL,

    /** 系统（平台自身）。 */
    SYSTEM,

    /** 对等 Agent（A2A 协作方）。 */
    AGENT_PEER
}
