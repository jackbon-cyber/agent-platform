package io.github.itaudio.agentplatform.plugin.deploy;

/**
 * 平台注册中心不可用或拒绝请求时抛出。
 *
 * <p><b>消息里绝不含凭据</b> —— 平台令牌只出现在 {@code Authorization} 头里。
 */
public class RegistryUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param message 可安全写入日志的错误说明
     */
    public RegistryUnavailableException(String message) {
        super(message);
    }

    /**
     * 构造异常。
     *
     * @param message 可安全写入日志的错误说明
     * @param cause   底层原因；可为 {@code null}
     */
    public RegistryUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
