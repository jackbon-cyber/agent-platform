package io.github.itaudio.agentplatform.core.prompt;

/**
 * 六级压缩后仍超限时的显式失败。
 *
 * <p>为什么失败而不是返回超限上下文：静默返回超限上下文会把问题推迟到模型调用处
 * 以更难定位的形式爆发；显式失败让调用方能明确降级（如截断任务或转人工）。
 */
public final class CompactionFailedException extends RuntimeException {

    /**
     * 以消息构造。
     *
     * @param message 失败说明（须包含已用级别与 Token 数）
     */
    public CompactionFailedException(String message) {
        super(message);
    }
}
