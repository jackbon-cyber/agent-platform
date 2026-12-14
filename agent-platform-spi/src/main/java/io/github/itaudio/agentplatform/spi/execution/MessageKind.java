package io.github.itaudio.agentplatform.spi.execution;

/**
 * 消息类型。
 *
 * <p>与 {@link MessageSenderType} 正交：发送方回答「谁说的」，类型回答「说的是什么」。
 * 二者缺一，审计都会退化成读字符串。
 */
public enum MessageKind {

    /** 纯文本。 */
    TEXT,

    /** 工具调用请求（模型发起）。 */
    TOOL_CALL_REQUEST,

    /** 工具调用结果（工具返回）。 */
    TOOL_CALL_RESULT,

    /** 错误。 */
    ERROR,

    /** 通知（系统提示，非对话内容）。 */
    NOTICE
}
