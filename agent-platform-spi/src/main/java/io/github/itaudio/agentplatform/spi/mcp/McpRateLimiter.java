package io.github.itaudio.agentplatform.spi.mcp;

/**
 * MCP 工具调用的按工具速率限制器。
 *
 * <p><b>为什么是契约</b>：spec 要求「平台 SHALL 支持按工具维度对 MCP 调用
 * 施加速率限制」且「超过速率限制的调用 SHALL 被拒绝并返回可区分的限流错误」。
 * 「按工具维度」是契约语义 —— 限制器的键是<b>工具调用名</b>，
 * 不是会话、不是智能体。
 *
 * <p><b>「不影响同一智能体的其他工具」</b>：限流键的粒度即这条保证的实现方式 ——
 * 一个工具被限流时，另一个工具的计数不受影响。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public interface McpRateLimiter {

    /**
     * 判断给定工具的本次调用是否允许。
     *
     * <p>实现 SHALL 在返回 {@code false} 时<b>不占用</b>配额 ——
     * 被拒绝的调用不应把窗口内的配额继续消耗掉。
     *
     * @param qualifiedName 工具的调用名（限流键）
     * @return 允许调用返回 {@code true}
     */
    boolean tryAcquire(String qualifiedName);

    /**
     * 返回该限流器当前生效的窗口内配额上限。
     *
     * @return 上限；不限流时返回 {@link Integer#MAX_VALUE}
     */
    int limit();

    /**
     * 速率限制超限异常。
     *
     * <p><b>为什么是独立类型</b>：spec 要求限流错误 SHALL <b>可区分</b>。
     * 若限流与权限拒绝共用一个异常类型，调用方与审计都无法区分
     * 「被策略拒绝」与「被限流拒绝」—— 而这两者的处置完全不同。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class McpRateLimitExceededException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明工具名与限额）
         */
        public McpRateLimitExceededException(String message) {
            super(message);
        }
    }
}
