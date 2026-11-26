package io.github.itaudio.agentplatform.runtime.session;

/**
 * 会话被占用时抛出 —— 同一会话的并发请求拿不到轮次。
 *
 * <p>与 {@link SessionTerminatedException} 分开：
 * 本异常表示"稍后重试可能成功"，而终止是"永不成功"。
 * 调用方据此决定是排队重试还是直接失败。
 */
public class SessionBusyException extends RuntimeException {

    /** 序列化版本号。 */
    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param sessionId 会话标识
     */
    public SessionBusyException(String sessionId) {
        super("会话正被占用，拒绝并发请求: " + sessionId);
    }
}
