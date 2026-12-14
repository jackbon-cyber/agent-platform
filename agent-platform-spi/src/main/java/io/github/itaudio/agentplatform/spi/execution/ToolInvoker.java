package io.github.itaudio.agentplatform.spi.execution;

/**
 * 真实的外部工具调用。
 *
 * <p><b>它只负责「做」，不负责「记」**：记账、防重、重试判定都在幂等边界里。
 * 把它抽成函数式接口，边界就能包住任何工具形态（MCP、本地技能、HTTP），
 * 而不必为每一种重写一遍防重逻辑。
 *
 * <p><b>实现方必须遵守</b>：
 * <ul>
 *   <li>调用不可幂等时，不得吞掉异常后假装成功；</li>
 *   <li>超时必须抛出 {@link ToolTimeoutException}，而不是当成普通失败 ——
 *       两者对外部副作用的含义完全不同。</li>
 * </ul>
 */
@FunctionalInterface
public interface ToolInvoker {

    /**
     * 执行调用。
     *
     * @param invocation 调用请求
     * @return 调用结果（JSON 文本）
     * @throws ToolTimeoutException 未在期限内完成时抛出
     * @throws ToolInvocationException 外部明确拒绝或失败时抛出
     */
    String invoke(ToolInvocation invocation) throws ToolTimeoutException, ToolInvocationException;
}
