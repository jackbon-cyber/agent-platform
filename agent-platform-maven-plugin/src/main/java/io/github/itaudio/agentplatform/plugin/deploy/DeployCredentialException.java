package io.github.itaudio.agentplatform.plugin.deploy;

/**
 * 发布凭据缺失或不可用时抛出。
 *
 * <p><b>消息里绝不含凭据内容</b> —— 只说「哪个来源、哪个变量名、哪个 serverId」没取到。
 * 消息本身会被 Maven 打进构建日志，因此它必须是安全的。
 */
public class DeployCredentialException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * 构造异常。
     *
     * @param message 可安全写入日志的错误说明
     */
    public DeployCredentialException(String message) {
        super(message);
    }
}
