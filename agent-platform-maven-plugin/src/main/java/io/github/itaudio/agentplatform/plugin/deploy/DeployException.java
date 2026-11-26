package io.github.itaudio.agentplatform.plugin.deploy;

/**
 * 发布失败时抛出 —— 推送失败或平台登记失败。
 *
 * <p><b>失败时平台注册中心与制品仓库均无残留</b>：
 * 消息里明确说清「平台注册中心未登记任何条目」，
 * 让人从错误消息就能确认外部状态是干净的。
 *
 * <p><b>消息里绝不含凭据</b>。
 */
public class DeployException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param message 可安全写入日志的错误说明
     */
    public DeployException(String message) {
        super(message);
    }

    /**
     * 构造异常。
     *
     * @param message 可安全写入日志的错误说明
     * @param cause   底层原因；可为 {@code null}
     */
    public DeployException(String message, Throwable cause) {
        super(message, cause);
    }
}
