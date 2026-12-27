package io.github.itaudio.agentplatform.adapter.alwayson.memory;

import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * `SendToUser` 单一出口的内存态存储。
 *
 * <p><b>序号按会话单调递增</b>：相同 `eventId` 的重复投递 MUST NOT 消耗新序号。
 */
public final class InMemoryUserDeliveryStore implements UserDeliveryStore {

    /** 投递事件标识 → 投递事实。 */
    private final Map<DeliveryKey, UserDelivery> deliveries = new HashMap<>(16);

    /** 会话键 → 当前最大序号。 */
    private final Map<SessionKey, Long> lastSequence = new HashMap<>(16);

    /** 共享锁。 */
    private final Object lock = new Object();

    @Override
    public UserDelivery append(
            String eventId, String tenantId, String sessionId,
            String payload, String toolCallId, Instant createdAt) {
        synchronized (lock) {
            DeliveryKey deliveryKey = new DeliveryKey(tenantId, eventId);
            UserDelivery existing = deliveries.get(deliveryKey);
            if (existing != null) {
                return existing;
            }
            SessionKey sessionKey = new SessionKey(tenantId, sessionId);
            long sequence = lastSequence.getOrDefault(sessionKey, 0L) + 1;
            UserDelivery created = new UserDelivery(
                    eventId, tenantId, sessionId, sequence, payload, toolCallId, createdAt);
            deliveries.put(deliveryKey, created);
            lastSequence.put(sessionKey, sequence);
            return created;
        }
    }

    @Override
    public List<UserDelivery> messages(
            String tenantId, String sessionId, long afterSequence, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("分页上限必须为正: " + limit);
        }
        synchronized (lock) {
            List<UserDelivery> result = new ArrayList<>();
            for (UserDelivery delivery : deliveries.values()) {
                if (delivery.tenantId().equals(tenantId)
                        && delivery.sessionId().equals(sessionId)
                        && delivery.sequence() > afterSequence) {
                    result.add(delivery);
                }
            }
            result.sort(Comparator.comparingLong(UserDelivery::sequence));
            return result.size() <= limit ? result : new ArrayList<>(result.subList(0, limit));
        }
    }

    @Override
    public Optional<UserDelivery> findByEventId(String tenantId, String eventId) {
        synchronized (lock) {
            return Optional.ofNullable(deliveries.get(new DeliveryKey(tenantId, eventId)));
        }
    }

    /** 投递事件唯一键。 */
    private record DeliveryKey(String tenantId, String eventId) {
    }

    /** 会话唯一键。 */
    private record SessionKey(String tenantId, String sessionId) {
    }
}
