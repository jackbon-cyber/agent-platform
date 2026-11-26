package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 进程内审计事件存储 —— 本期默认的 {@link AuditEventStore} 实现。
 *
 * <p><b>只追加，不可修改</b>：本类没有 update / delete 方法 ——
 * 业务方想改审计记录也改不了，这是结构性保证。
 *
 * <p><b>检索按时间升序</b>：时间有序是审计检索的硬要求。
 */
public final class InMemoryAuditEventStore implements AuditEventStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 审计事件列表，按追加顺序。 */
    private final List<AuditEvent> events = new ArrayList<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryAuditEventStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized void append(AuditEvent event) {
        String tenantId = tenantFilter.currentTenant();
        events.add(new AuditEvent(
                tenantId, event.actor(), event.action(), event.target(),
                event.result(), event.detail(), event.occurredAt()));
    }

    @Override
    public synchronized List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        String tenantId = tenantFilter.currentTenant();
        List<AuditEvent> result = new ArrayList<>();
        for (AuditEvent event : events) {
            if (!tenantId.equals(event.tenantId())) {
                continue;
            }
            if (actor != null && !actor.isBlank() && !actor.equals(event.actor())) {
                continue;
            }
            if (target != null && !target.isBlank() && !target.equals(event.target())) {
                continue;
            }
            if (action != null && action != event.action()) {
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
        result.sort(Comparator.comparing(AuditEvent::occurredAt)
                .thenComparing(AuditEvent::target));
        return List.copyOf(result);
    }

    @Override
    public synchronized long count() {
        String tenantId = tenantFilter.currentTenant();
        return events.stream().filter(event -> tenantId.equals(event.tenantId())).count();
    }
}
