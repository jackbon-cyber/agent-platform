package io.github.itaudio.agentplatform.core.capability.mcp;

/**
 * MCP 服务器连接失败异常 —— 装配期失败，指明是哪个服务器。
 *
 * <p><b>为什么是独立类型</b>：spec 要求
 * 「必需服务器连接失败时装配失败并指明服务器名」。
 * 若沿用通用的 {@link IllegalStateException}，调用方无法把
 * 「服务器连不上」与「配置非法」区分开 ——
 * 而两者的处置完全不同（前者是环境问题，后者是定义错误）。
 */
public final class McpConnectionException extends RuntimeException {

    /**
     * 以消息与原因构造。
     *
     * @param message 错误消息；须指明服务器名
     * @param cause   原因
     */
    public McpConnectionException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * 以消息构造。
     *
     * @param message 错误消息；须指明服务器名
     */
    public McpConnectionException(String message) {
        super(message);
    }
}
