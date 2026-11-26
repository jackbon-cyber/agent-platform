package io.github.itaudio.agentplatform.adapter.audit.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.audit.AuditSinkPort;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 进程内审计落地适配器 —— 审计落地端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 数据库或文件型审计落地不可用时平台 SHALL 使用降级实现而非直接失败。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>只追加，不可修改</b>：
 * 本类没有 update / delete 方法 ——
 * 业务方想改审计记录也改不了，这是结构性保证，
 * 与既有 {@code AuditEventStore} 的约定一致。
 *
 * <p><b>归档是「移动」而不是「删除」</b>：
 * 被归档的事件仍可经 {@link #searchArchived} 查到 ——
 * 归档区容量可以无限增长，但<b>可查性</b>不受影响。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalAuditSinkAdapter implements AuditSinkPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.AUDIT_SINK_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = AuditSinkPort.PORT_ID;

    /** 活动区事件列表，按追加顺序。 */
    private final List<AuditEvent> activeEvents = new ArrayList<>();

    /** 归档区事件列表，按归档顺序。 */
    private final List<AuditEvent> archivedEvents = new ArrayList<>();

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "true"));
    }

    @Override
    public synchronized void append(AuditEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("审计事件不能为空");
        }
        activeEvents.add(event);
    }

    @Override
    public synchronized List<AuditEvent> search(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        return matching(activeEvents, actor, target, action, from, to);
    }

    @Override
    public synchronized long count() {
        return activeEvents.size();
    }

    @Override
    public synchronized int archiveBefore(Instant before) {
        if (before == null) {
            throw new IllegalArgumentException("归档水位线不能为空");
        }
        List<AuditEvent> toArchive = new ArrayList<>();
        for (AuditEvent event : activeEvents) {
            if (event.occurredAt().isBefore(before)) {
                toArchive.add(event);
            }
        }
        // 归档不得丢记录 —— 事件移入归档区，而不是被丢弃。
        activeEvents.removeAll(toArchive);
        archivedEvents.addAll(toArchive);
        return toArchive.size();
    }

    @Override
    public synchronized List<AuditEvent> searchArchived(
            String actor, String target, AuditAction action, Instant from, Instant to) {
        return matching(archivedEvents, actor, target, action, from, to);
    }

    @Override
    public synchronized long archivedCount() {
        return archivedEvents.size();
    }

    /**
     * 按条件过滤事件列表并按时间升序返回。
     *
     * @param events 事件列表
     * @param actor  操作主体；不限时为 {@code null}
     * @param target 目标对象；不限时为 {@code null}
     * @param action 动作类型；不限时为 {@code null}
     * @param from   起始时刻（含）；不限时为 {@code null}
     * @param to     结束时刻（含）；不限时为 {@code null}
     * @return 命中事件列表
     */
    private static List<AuditEvent> matching(
            List<AuditEvent> events,
            String actor,
            String target,
            AuditAction action,
            Instant from,
            Instant to) {
        List<AuditEvent> result = new ArrayList<>();
        for (AuditEvent event : events) {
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
}
