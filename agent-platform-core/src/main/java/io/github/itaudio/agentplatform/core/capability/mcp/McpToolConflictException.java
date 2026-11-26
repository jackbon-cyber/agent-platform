package io.github.itaudio.agentplatform.core.capability.mcp;

/**
 * MCP 工具名冲突异常 —— 重名时拒绝注册，指明冲突的工具名。
 *
 * <p><b>为什么是独立类型</b>：spec 要求
 * 「重名时 SHALL 拒绝注册并指明冲突」。
 * 独立类型让调用方能把「名字撞了」与「连接失败」「配置非法」区分开。
 */
public final class McpToolConflictException extends RuntimeException {

    /**
     * 以消息构造。
     *
     * @param message 错误消息；须指明冲突的工具名
     */
    public McpToolConflictException(String message) {
        super(message);
    }
}
