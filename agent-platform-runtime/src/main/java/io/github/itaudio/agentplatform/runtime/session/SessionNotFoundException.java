package io.github.itaudio.agentplatform.runtime.session;

/**
 * 会话不存在时抛出。
 *
 * <p>与 {@link SessionTerminatedException} 分开：
 * 前者可能可重试（换个会话标识），后者不可恢复。
 */
public class SessionNotFoundException extends RuntimeException {

    /** 序列化版本号。 */
    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param sessionId 会话标识
     */
    public SessionNotFoundException(String sessionId) {
        super("会话不存在: " + sessionId);
    }
}
