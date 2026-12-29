package io.github.itaudio.agentplatform.core.prompt;

/**
 * 压缩引擎的消息单元。
 *
 * <p>为什么只携带角色与文本：压缩决策只需要这两项；
 * 结构化载荷由调用方在调用前序列化为文本，避免引擎绑定任何框架类型。
 *
 * @param role 消息角色
 * @param text 消息文本
 */
public record CompactionMessage(CompactionRole role, String text) {

    /** 构造并校验消息单元。 */
    public CompactionMessage {
        if (role == null) {
            throw new IllegalArgumentException("压缩消息角色不能为空");
        }
        text = text == null ? "" : text;
    }
}
