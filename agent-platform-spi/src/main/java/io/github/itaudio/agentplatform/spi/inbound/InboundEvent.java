package io.github.itaudio.agentplatform.spi.inbound;

import java.time.Instant;

/**
 * 渠道事件 —— 常驻 Agent 的统一触发输入。
 *
 * <p><b>为什么需要统一事件</b>：手机、Web、Slack、邮件、定时、Webhook 与其他 Agent
 * 都向同一段对话投递事件；若各渠道各自建任务，同一目标会出现多份任务副本。
 *
 * <p><b>身份口径</b>：{@code tenantId + channelType + externalEventId} 唯一，
 * 与尝试次数无关，网络重试 MUST NOT 创建新事件。
 *
 * @param eventId          平台侧事件标识
 * @param tenantId         租户标识
 * @param channelType      渠道类型（web / mobile / slack / email / webhook / timer / agent）
 * @param externalEventId  投递方生成的幂等事件标识
 * @param sessionId        会话标识
 * @param trustLevel       来源可信度
 * @param payload          事件载荷（JSON 文本）
 * @param receivedAt       接收时刻
 */
public record InboundEvent(
        String eventId,
        String tenantId,
        String channelType,
        String externalEventId,
        String sessionId,
        InboundEventSourceTrust trustLevel,
        String payload,
        Instant receivedAt) {

    /** 渠道/Webhook 等基础设施标识常量前缀。 */
    public static final String EVENT_ID_PREFIX = "evt-";

    /**
     * 紧凑构造：必填字段校验。
     *
     * @throws IllegalArgumentException 任一必填字段为空时抛出
     */
    public InboundEvent {
        requireText(eventId, "事件标识");
        requireText(tenantId, "租户标识");
        requireText(channelType, "渠道类型");
        requireText(externalEventId, "外部事件标识");
        requireText(sessionId, "会话标识");
        if (trustLevel == null) {
            throw new IllegalArgumentException("来源可信度不能为空");
        }
        requireText(payload, "事件载荷");
        if (receivedAt == null) {
            throw new IllegalArgumentException("接收时刻不能为空");
        }
    }

    /**
     * 校验非空文本。
     *
     * @param value 待校验文本
     * @param label 字段名（用于错误信息）
     */
    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
    }
}
