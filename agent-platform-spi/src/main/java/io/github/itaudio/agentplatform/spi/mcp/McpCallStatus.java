package io.github.itaudio.agentplatform.spi.mcp;

/**
 * MCP 调用的结果状态枚举。
 *
 * <p><b>为什么需要区分状态</b>：spec 要求审计记录含「结果状态」，
 * 且不同状态的<b>处置</b>不同 ——
 * 成功与工具失败照常执行；被权限策略拒绝的工具
 * SHALL NOT 被执行；被限流拒绝的调用 SHALL 返回<b>可区分的限流错误</b>。
 * 若状态只有一个「失败」，限流错误与权限拒绝在审计里就无从区分。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public enum McpCallStatus {

    /** 调用成功。 */
    SUCCESS,

    /** 工具自身返回失败（工具已执行，但结论为失败）。 */
    TOOL_FAILED,

    /** 被权限策略拒绝 —— 工具<b>未被执行</b>。 */
    PERMISSION_DENIED,

    /** 被速率限制拒绝 —— 工具<b>未被执行</b>。 */
    RATE_LIMITED,

    /** 调用过程出错（连接中断、协议错误等）—— 工具执行结果未知。 */
    ERROR
}
