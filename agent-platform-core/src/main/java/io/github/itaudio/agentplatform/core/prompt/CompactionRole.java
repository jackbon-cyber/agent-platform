package io.github.itaudio.agentplatform.core.prompt;

/**
 * 压缩引擎使用的消息角色。
 *
 * <p>为什么独立于框架消息类型：压缩只关心「谁说的、能否省略」，
 * 不关心框架内部形态；独立枚举让引擎保持零框架依赖且可独立测试。
 */
public enum CompactionRole {

    /** 用户消息。 */
    USER,

    /** 智能体消息。 */
    ASSISTANT,

    /** 工具结果消息。 */
    TOOL,

    /** 历史摘要消息（由摘要器产生）。 */
    SUMMARY,

    /** 系统或稳定前缀消息（永不压缩）。 */
    SYSTEM
}
