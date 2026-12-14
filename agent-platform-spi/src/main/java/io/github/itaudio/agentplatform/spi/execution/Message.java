package io.github.itaudio.agentplatform.spi.execution;

import java.time.Instant;

/**
 * 消息事实 —— 交互过程中「发生了什么」的<b>只追加</b>记录。
 *
 * <p><b>追加，不原地改写</b>：审计要的是「当时发生了什么」，
 * 不是「最后剩下什么」。因此本类型<b>没有</b>修改方法，
 * 数据库层也不授予 UPDATE/DELETE 权限。
 *
 * <p><b>载荷是结构化文本</b>：JSON 文本由调用方负责序列化，
 * SPI 不绑定任何 JSON 库（保持零技术栈依赖）。
 *
 * @param messageId     消息标识
 * @param tenantId      租户标识
 * @param sessionId     所属会话
 * @param instructionId 所属指令；会话级消息可为 {@code null}
 * @param sequence      会话内单调递增序号
 * @param senderType    发送方类型
 * @param kind          消息类型
 * @param payload       结构化载荷（JSON 文本）
 * @param occurredAt    发生时刻
 */
public record Message(
        String messageId,
        String tenantId,
        String sessionId,
        String instructionId,
        long sequence,
        MessageSenderType senderType,
        MessageKind kind,
        String payload,
        Instant occurredAt) {

    /**
     * 构造并校验消息事实。
     *
     * @throws IllegalArgumentException 必填项缺失或序号非正时抛出
     */
    public Message {
        if (messageId == null || messageId.isBlank()) {
            throw new IllegalArgumentException("消息标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("所属会话标识不能为空");
        }
        if (sequence < 1) {
            throw new IllegalArgumentException("消息序号必须从 1 开始: " + sequence);
        }
        if (senderType == null) {
            throw new IllegalArgumentException("发送方类型不能为空");
        }
        if (kind == null) {
            throw new IllegalArgumentException("消息类型不能为空");
        }
        if (payload == null || payload.isBlank()) {
            throw new IllegalArgumentException("消息载荷不能为空（无内容请用空 JSON 对象）");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("消息发生时刻不能为空");
        }
    }

    /**
     * 是否来自用户。
     *
     * @return 用户消息返回 {@code true}
     */
    public boolean fromUser() {
        return senderType == MessageSenderType.USER;
    }
}
