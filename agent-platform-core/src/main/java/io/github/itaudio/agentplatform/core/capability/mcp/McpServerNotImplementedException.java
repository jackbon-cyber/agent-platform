package io.github.itaudio.agentplatform.core.capability.mcp;

/**
 * 「MCP 服务端端点尚未实现」的可定位异常。
 *
 * <p><b>为什么需要独立的异常类型</b>：完整的 MCP 服务端属 P3 推迟至后续变更。
 * 用户声明 {@code mcp.server} 并配置 {@code exposedTools} 时，
 * 那是在要求平台<b>真的</b>把工具发布成 MCP 服务端 ——
 * 若只给出「装配成功」的假象，用户会以为工具已经可被外部 MCP 客户端调用，
 * 那比明确报错更糟。
 *
 * <p>独立类型让调用方可以<b>精确区分</b>：
 * 「尚未实现」≠「配置非法」≠「能力未注册」——
 * 三者的处置完全不同（等后续版本 / 改配置 / 检查声明）。
 */
public class McpServerNotImplementedException extends IllegalStateException {

    /**
     * 构造异常。
     *
     * @param message 错误消息；不可为空白
     */
    public McpServerNotImplementedException(String message) {
        super(message);
    }
}
