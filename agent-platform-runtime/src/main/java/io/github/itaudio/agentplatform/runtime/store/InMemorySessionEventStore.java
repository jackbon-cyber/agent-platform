package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程内会话事件存储 —— 本期默认的 {@link SessionEventStore} 实现。
 *
 * <p><b>事件只追加</b>：没有更新与删除操作 ——
 * 会话续用时新增事件，此前的事件原样保留。
 *
 * <p><b>序号在会话内单调递增</b>，从 1 开始 ——
 * 使"此前的事件"与"本次新增的记录"可区分且可排序。
 */
public final class InMemorySessionEventStore implements SessionEventStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 会话标识 → 该会话的事件列表（按序号升序）。 */
    private final Map<String, List<SessionEvent>> events = new LinkedHashMap<>();

    /** 会话标识 → 下一个事件序号。 */
    private final Map<String, AtomicLong> sequences = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemorySessionEventStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized void append(SessionEvent event) {
        String tenantId = tenantFilter.currentTenant();
        SessionEvent scoped = new SessionEvent(
                tenantId, event.sessionId(), event.sequence(), event.type(),
                event.payload(), event.occurredAt());
        events.computeIfAbsent(scoped.sessionId(), ignored -> new ArrayList<>()).add(scoped);
    }

    @Override
    public synchronized List<SessionEvent> listBySession(String sessionId) {
        return listBySessionInRange(sessionId, null, null);
    }

    @Override
    public synchronized List<SessionEvent> listBySessionInRange(
            String sessionId, Instant from, Instant to) {
        if (sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        String tenantId = tenantFilter.currentTenant();
        List<SessionEvent> stored = events.get(sessionId);
        if (stored == null) {
            return List.of();
        }
        List<SessionEvent> result = new ArrayList<>();
        for (SessionEvent event : stored) {
            if (!tenantId.equals(event.tenantId())) {
                continue;
            }
            if (from != null && event.occurredAt().isBefore(from)) {
                continue;
            }
            if (to != null && event.occurredAt().isAfter(to)) {
                continue;
            }
            result.add(event);
        }
        result.sort(java.util.Comparator.comparingLong(SessionEvent::sequence));
        return List.copyOf(result);
    }

    @Override
    public synchronized long nextSequence(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return 1L;
        }
        AtomicLong counter = sequences.computeIfAbsent(sessionId, ignored -> new AtomicLong());
        return counter.incrementAndGet();
    }
}
