package io.github.itaudio.agentplatform.spi.execution;

import java.time.Instant;

/**
 * 发件箱事件 —— 与业务事实<b>同事务</b>落库的待投递事件。
 *
 * <p><b>它解决的问题</b>：「数据库提交了，消息却没发出去」的双写窗口。
 * 只要事件与业务数据在同一事务里，就不可能出现「业务成功而事件丢失」。
 *
 * <p><b>代价是至少一次投递</b>：投递器可能在推送成功后、标记前崩溃，
 * 于是同一条事件被推两次。因此<b>消费方必须按事件标识去重</b> ——
 * 这一点写进契约，而不是靠运气。
 *
 * @param eventId       事件标识（消费方的去重依据）
 * @param tenantId      租户标识
 * @param aggregateType 聚合类型（如 {@code instruction}）
 * @param aggregateId   聚合标识
 * @param eventType     事件类型（如 {@code instruction-completed}）
 * @param payload       载荷（JSON 文本）
 * @param status        投递状态
 * @param attempt       已投递尝试次数
 * @param createdAt     写入时刻
 * @param sentAt        投递成功时刻；未投递时为 {@code null}
 */
public record OutboxEvent(
        String eventId,
        String tenantId,
        String aggregateType,
        String aggregateId,
        String eventType,
        String payload,
        OutboxStatus status,
        int attempt,
        Instant createdAt,
        Instant sentAt) {

    /**
     * 构造并校验事件。
     *
     * @throws IllegalArgumentException 必填项缺失或尝试次数为负时抛出
     */
    public OutboxEvent {
        if (eventId == null || eventId.isBlank()) {
            throw new IllegalArgumentException("事件标识不能为空 —— 它是消费方去重的唯一依据");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (aggregateType == null || aggregateType.isBlank()) {
            throw new IllegalArgumentException("聚合类型不能为空");
        }
        if (aggregateId == null || aggregateId.isBlank()) {
            throw new IllegalArgumentException("聚合标识不能为空");
        }
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("事件类型不能为空");
        }
        if (payload == null) {
            throw new IllegalArgumentException("载荷不能为空（无内容请用空 JSON 对象）");
        }
        if (status == null) {
            throw new IllegalArgumentException("投递状态不能为空");
        }
        if (attempt < 0) {
            throw new IllegalArgumentException("尝试次数不能为负: " + attempt);
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("写入时刻不能为空");
        }
        if (status == OutboxStatus.SENT && sentAt == null) {
            throw new IllegalArgumentException("已发送的事件必须有发送时刻");
        }
    }

    /**
     * 标记为已发送。
     *
     * @param at 发送时刻
     * @return 新事件
     */
    public OutboxEvent markSent(Instant at) {
        return new OutboxEvent(
                eventId, tenantId, aggregateType, aggregateId, eventType, payload,
                OutboxStatus.SENT, attempt + 1, createdAt, at);
    }

    /**
     * 记录一次投递失败。
     *
     * <p><b>不丢弃</b>：失败的事件留在待发送集合里，等待下一次扫描。
     *
     * @return 新事件
     */
    public OutboxEvent markFailedAttempt() {
        return new OutboxEvent(
                eventId, tenantId, aggregateType, aggregateId, eventType, payload,
                OutboxStatus.PENDING, attempt + 1, createdAt, null);
    }
}
