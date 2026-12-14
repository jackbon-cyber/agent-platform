package io.github.itaudio.agentplatform.adapter.execution.memory;

import io.github.itaudio.agentplatform.spi.execution.OutboxEvent;
import io.github.itaudio.agentplatform.spi.execution.OutboxStatus;
import io.github.itaudio.agentplatform.spi.execution.store.OutboxStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存态发件箱 —— 开发、测试与无数据库部署使用。
 *
 * <p><b>语义必须与数据库实现一致</b>：
 * 事件标识唯一、待发送按写入时刻升序、失败不丢事件。
 * 内存实现若「宽松一点」，测试就会全绿而生产出事。
 *
 * <p><b>它不模拟事务回滚</b>：真实的事务原子性由数据库保证，
 * 内存实现只保证「追加即存在」。需要验证回滚语义的测试必须跑真实数据库。
 */
public final class InMemoryOutboxStore implements OutboxStore {

    /** 租户标识。 */
    private final String tenantId;

    /** 事件：事件标识 → 事件（保持插入顺序）。 */
    private final Map<String, OutboxEvent> events = new LinkedHashMap<>();

    /**
     * 构造发件箱。
     *
     * @param tenantId 租户标识
     */
    public InMemoryOutboxStore(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        this.tenantId = tenantId;
    }

    @Override
    public synchronized OutboxEvent append(OutboxEvent event) {
        if (!tenantId.equals(event.tenantId())) {
            throw new IllegalArgumentException("事件租户与发件箱租户不一致: " + event.tenantId());
        }
        if (events.containsKey(event.eventId())) {
            // 事件标识是消费方去重的依据，重复写入说明调用方在重放。
            throw new IllegalArgumentException("事件标识重复: " + event.eventId());
        }
        events.put(event.eventId(), event);
        return event;
    }

    @Override
    public synchronized List<OutboxEvent> pending(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        List<OutboxEvent> pending = new ArrayList<>();
        for (OutboxEvent event : events.values()) {
            if (!tenantId.equals(event.tenantId())) {
                continue;
            }
            if (event.status() != OutboxStatus.PENDING) {
                continue;
            }
            if (pending.size() >= limit) {
                break;
            }
            pending.add(event);
        }
        pending.sort(Comparator.comparing(OutboxEvent::createdAt));
        return List.copyOf(pending);
    }

    @Override
    public synchronized OutboxEvent markSent(String eventId, Instant sentAt) {
        OutboxEvent updated = require(eventId).markSent(sentAt);
        events.put(eventId, updated);
        return updated;
    }

    @Override
    public synchronized OutboxEvent markFailedAttempt(String eventId) {
        OutboxEvent updated = require(eventId).markFailedAttempt();
        events.put(eventId, updated);
        return updated;
    }

    /**
     * 取事件，不存在即报错。
     *
     * @param eventId 事件标识
     * @return 事件
     */
    private OutboxEvent require(String eventId) {
        OutboxEvent event = events.get(eventId);
        if (event == null || !tenantId.equals(event.tenantId())) {
            throw new IllegalArgumentException("事件不存在: " + eventId);
        }
        return event;
    }
}
