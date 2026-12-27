package io.github.itaudio.agentplatform.adapter.alwayson.memory;

import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventRegistration;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 渠道事件的内存态去重存储 —— 开发测试与无数据库部署使用。
 *
 * <p><b>语义必须与 PostgreSQL 实现一致</b>：唯一身份
 * {@code tenantId + channelType + externalEventId} 在并发下也只登记一条事件。
 */
public final class InMemoryInboundEventStore implements InboundEventStore {

    /** 唯一身份 → 事件标识。 */
    private final Map<Identity, String> identityIndex = new ConcurrentHashMap<>(16);

    /** 事件标识 → 事件事实。 */
    private final Map<String, InboundEvent> events = new HashMap<>(16);

    /** 共享锁：保证「查索引 + 写事实」在单进程内原子完成。 */
    private final Object lock = new Object();

    @Override
    public InboundEventRegistration register(InboundEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("渠道事件不能为空");
        }
        Identity identity = new Identity(event.tenantId(), event.channelType(), event.externalEventId());
        synchronized (lock) {
            String existingId = identityIndex.get(identity);
            if (existingId != null) {
                return new InboundEventRegistration(events.get(existingId), true);
            }
            identityIndex.put(identity, event.eventId());
            events.put(event.eventId(), event);
            return new InboundEventRegistration(event, false);
        }
    }

    /** 渠道事件去重身份。 */
    private record Identity(String tenantId, String channelType, String externalEventId) {
    }
}
