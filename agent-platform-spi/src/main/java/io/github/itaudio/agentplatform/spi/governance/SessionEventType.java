package io.github.itaudio.agentplatform.spi.governance;

/**
 * 会话事件类型。
 *
 * <p>类型集合覆盖会话生命周期中的关键动作 ——
 * 业务方据此区分"这条记录意味着什么"。
 */
public enum SessionEventType {

    /** 会话创建。 */
    SESSION_CREATED,

    /** 会话被续用（携带既有会话标识再次交互）。 */
    SESSION_RESUMED,

    /** 收到一次用户输入。 */
    INPUT_RECEIVED,

    /** 产生一次智能体输出。 */
    OUTPUT_PRODUCED,

    /** 工具被调用。 */
    TOOL_INVOKED,

    /** 工具调用被权限策略拒绝。 */
    PERMISSION_DENIED,

    /** 会话被终止。 */
    SESSION_TERMINATED,

    /** 运行失败。 */
    RUN_FAILED
}
