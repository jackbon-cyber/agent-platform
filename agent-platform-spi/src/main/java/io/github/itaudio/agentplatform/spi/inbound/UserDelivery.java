package io.github.itaudio.agentplatform.spi.inbound;

import java.time.Instant;

/**
 * 对外用户投递事实 —— `SendToUser` 唯一出口的有序记录。
 *
 * <p><b>为什么必须有 sequence</b>：实时通知只告诉客户端「数据有变化」，
 * 客户端发现序号缺口时以数据库为准重拉，避免通知丢失或乱序。
 *
 * @param eventId    投递事件标识（跨重试稳定）
 * @param tenantId   租户标识
 * @param sessionId  会话标识
 * @param sequence   会话内单调递增序号
 * @param payload    投递正文（JSON 文本）
 * @param toolCallId 关联的工具调用流水标识
 * @param createdAt  创建时刻
 */
public record UserDelivery(
        String eventId,
        String tenantId,
        String sessionId,
        long sequence,
        String payload,
        String toolCallId,
        Instant createdAt) {

    /** 投递事件标识前缀。 */
    public static final String DELIVERY_ID_PREFIX = "delivery-";
}
