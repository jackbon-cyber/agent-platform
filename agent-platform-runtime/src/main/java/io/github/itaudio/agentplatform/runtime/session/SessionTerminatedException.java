package io.github.itaudio.agentplatform.runtime.session;

/**
 * 会话已被终止时抛出 —— 与其它会话错误<b>可区分</b>。
 *
 * <p>规格要求「会话终止后拒绝新输入，平台拒绝该请求并返回可区分的错误」。
 * 之所以要单独的异常类型而不是复用通用异常：
 * 调用方需要据此区分"会话已终止，续用不了"与"会话不存在"——
 * 两者的处置方式完全不同（前者不可恢复，后者可能可重试）。
 */
public class SessionTerminatedException extends RuntimeException {

    /** 序列化版本号。 */
    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param sessionId 会话标识
     */
    public SessionTerminatedException(String sessionId) {
        super("会话已终止，拒绝新输入: " + sessionId);
    }
}
