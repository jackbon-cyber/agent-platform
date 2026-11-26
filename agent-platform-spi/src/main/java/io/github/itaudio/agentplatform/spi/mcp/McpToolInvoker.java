package io.github.itaudio.agentplatform.spi.mcp;

import java.util.Map;

/**
 * MCP 工具调用器 —— 权限策略、限流与审计的统一入口。
 *
 * <p><b>为什么把三者收敛到一个契约</b>：spec 要求 MCP 工具的每次调用
 * 都受三条约束 —— 权限策略（允许 / 询问 / 拒绝）、
 * 按工具限流、以及调用审计。
 * 若这三条各走各的入口，就可能出现「走了审计但没走限流」的旁路 ——
 * 约束就退化成约定而非事实。
 * 本契约是<b>唯一</b>的调用路径：能力经它调用工具，三条约束在实现内依次生效。
 *
 * <p><b>拒绝的工具 SHALL NOT 被执行</b>：权限策略为拒绝时，
 * 实现 SHALL 在<b>触碰 MCP 服务器之前</b>返回拒绝结论。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public interface McpToolInvoker {

    /**
     * 调用一个 MCP 工具。
     *
     * <p>实现 SHALL 依次执行：权限判定 → 速率限制 → 实际调用 → 审计记录。
     * 无论在哪一步失败，审计记录 SHALL 都被写入（失败也要留痕）。
     *
     * @param qualifiedName 工具的调用名（带命名空间前缀）；不可为空白
     * @param arguments     调用参数；无参数时传空映射
     * @return 调用结果；被拒绝时返回失败结果并说明拒绝原因
     * @throws McpRateLimiter.McpRateLimitExceededException 被限流拒绝时抛出
     */
    McpToolResult invoke(String qualifiedName, Map<String, Object> arguments);

    /**
     * 返回该调用器已注册的 MCP 工具清单。
     *
     * @return 工具描述列表；无工具时返回空列表
     */
    java.util.List<McpToolDescriptor> tools();
}
