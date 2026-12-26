package io.github.itaudio.agentplatform.spi.execution;

/**
 * 工具调用超时 —— <b>不是失败</b>。
 *
 * <p>它表示「请求已发出，但没在期限内拿到答复」。
 * 此时外部动作<b>可能已经发生</b>：邮件可能已发出、款项可能已扣。
 *
 * <p><b>因此绝不能被当成可重试的失败</b>：
 * 捕获它之后必须转入结果未知的处置（查证或人工），
 * 而不是重新调用一次。
 *
 * <p>继承 {@link RuntimeException}：它是运行期事实，
 * 且不处理它也不会被编译器逼着写一个错误的 catch。
 */
public class ToolTimeoutException extends RuntimeException {

    /** 工具标识。 */
    private final String toolId;

    /**
     * 构造超时异常。
     *
     * @param toolId  工具标识
     * @param message 说明
     * @param cause   原始异常；可为 {@code null}
     */
    public ToolTimeoutException(String toolId, String message, Throwable cause) {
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
