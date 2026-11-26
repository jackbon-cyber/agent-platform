package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 会话事件实体 —— 会话生命周期中的一条可查询记录。
 *
 * <p>事件是<b>追加</b>的：续用会话时新增事件，此前的事件<b>原样保留</b>。
 * 事件序号 {@code sequence} 在会话内单调递增，由会话服务在写入时分配，
 * 使"此前的事件"与"本次新增的记录"可区分且可排序。
 *
 * @param tenantId  租户标识
 * @param sessionId 会话标识
 * @param sequence  会话内单调递增的事件序号
 * @param type      事件类型
 * @param payload   事件载荷（已脱敏）
 * @param occurredAt 事件发生时刻
 */
public record SessionEvent(
        String tenantId,
        String sessionId,
        long sequence,
        SessionEventType type,
        String payload,
        Instant occurredAt) {

    /**
     * 构造并校验会话事件实体。
     *
     * @param tenantId   租户标识
     * @param sessionId  会话标识
     * @param sequence   事件序号
     * @param type       事件类型
     * @param payload    事件载荷
     * @param occurredAt 发生时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public SessionEvent {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (sequence < 1) {
            throw new IllegalArgumentException("事件序号必须从 1 开始: " + sequence);
        }
        if (type == null) {
            throw new IllegalArgumentException("事件类型不能为空");
        }
        if (payload == null) {
            throw new IllegalArgumentException("事件载荷不能为空");
        }
        if (occurredAt == null) {
            throw new IllegalArgumentException("事件发生时刻不能为空");
        }
    }
}
