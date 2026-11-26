package io.github.itaudio.agentplatform.spi.mcp;

import java.util.Map;

/**
 * MCP 工具的调用结果。
 *
 * <p><b>为什么是契约而不是字符串</b>：工具结果可能既包含文本内容，
 * 又需要携带「是否失败」这一结构化结论 ——
 * 让每个实现各自决定「失败用异常还是用结果里的标记」，
 * 审计结论就会在实现之间漂移。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 *
 * @param content    结果内容（供模型消费）
 * @param isError    是否为失败结果
 * @param serverName 产生该结果的服务器名称
 */
public record McpToolResult(String content, boolean isError, String serverName) {

    /**
     * 构造成功结果。
     *
     * @param content    结果内容；不可为 {@code null}
     * @param serverName 服务器名称
     * @return 成功结果
     */
    public static McpToolResult success(String content, String serverName) {
        return new McpToolResult(content == null ? "" : content, false, serverName);
    }

    /**
     * 构造失败结果。
     *
     * @param content    失败说明；不可为 {@code null}
     * @param serverName 服务器名称
     * @return 失败结果
     */
    public static McpToolResult failure(String content, String serverName) {
        return new McpToolResult(content == null ? "" : content, true, serverName);
    }
}
