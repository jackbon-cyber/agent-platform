package io.github.itaudio.agentplatform.spi.execution;

/**
 * 工具调用明确失败 —— 外部系统拒绝或报错。
 *
 * <p>与 {@link ToolTimeoutException} 的区别是<b>可断言性</b>：
 * 本异常表示「可以确认这次调用没有产生副作用」（参数非法、权限不足、对方明确拒绝）。
 * 只有这种情形才允许自动重试。
 *
 * <p><b>实现方不得在「不确定是否发生」时抛本异常</b>：
 * 那会把一次可能已生效的调用伪装成可重试的失败。
 */
public class ToolInvocationException extends RuntimeException {

    /** 工具标识。 */
    private final String toolId;

    /**
     * 构造失败异常。
     *
     * @param toolId  工具标识
     * @param message 说明
     * @param cause   原始异常；可为 {@code null}
     */
    public ToolInvocationException(String toolId, String message, Throwable cause) {
        super(message, cause);
        this.toolId = toolId;
    }

    /**
     * 工具标识。
     *
     * @return 工具标识
     */
    public String toolId() {
        return toolId;
    }
}
