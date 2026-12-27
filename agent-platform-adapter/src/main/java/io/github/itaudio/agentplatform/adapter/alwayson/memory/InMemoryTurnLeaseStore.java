package io.github.itaudio.agentplatform.adapter.alwayson.memory;

import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Turn 租约的内存态存储 —— 每会话至多一个活跃租约。
 *
 * <p><b>抢占规则</b>：用户新指令插队只影响排队顺序，不打断正在执行的 Turn；
 * 旧租约过期后由恢复流程回收，新租约才可获取。
 */
public final class InMemoryTurnLeaseStore implements TurnLeaseStore {

    /** 会话键 → 活跃租约标识。 */
    private final Map<SessionKey, String> activeBySession = new HashMap<>(16);

    /** 租约标识 → 租约事实。 */
    private final Map<String, TurnLease> leases = new HashMap<>(16);

    /** 共享锁：保证获取/释放的原子性。 */
    private final Object lock = new Object();

    @Override
    public Optional<TurnLease> activeLease(String tenantId, String sessionId, Instant now) {
        synchronized (lock) {
            String leaseId = activeBySession.get(new SessionKey(tenantId, sessionId));
            if (leaseId == null) {
                return Optional.empty();
            }
            TurnLease lease = leases.get(leaseId);
            return lease != null && lease.isActive(now) ? Optional.of(lease) : Optional.empty();
        }
    }

    @Override
    public TurnLease acquire(TurnLease lease, Instant now) {
        if (lease == null) {
            throw new IllegalArgumentException("租约不能为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        synchronized (lock) {
            SessionKey key = new SessionKey(lease.tenantId(), lease.sessionId());
            String activeId = activeBySession.get(key);
            if (activeId != null) {
                TurnLease active = leases.get(activeId);
                if (active != null && active.isActive(now)) {
                    throw new IllegalStateException("会话已有活跃租约: " + activeId);
                }
                activeBySession.remove(key);
            }
            if (lease.isExpired(now) || lease.releasedAt() != null) {
                throw new IllegalArgumentException("待获取的租约必须处于未到期且未释放状态");
            }
            activeBySession.put(key, lease.leaseId());
            leases.put(lease.leaseId(), lease);
            return lease;
        }
    }

    @Override
    public TurnLease release(String tenantId, String sessionId, String leaseId, Instant now) {
        synchronized (lock) {
            TurnLease current = leases.get(leaseId);
            if (current == null || !current.tenantId().equals(tenantId)
                    || !current.sessionId().equals(sessionId)) {
                throw new IllegalStateException("租约不存在或不属于该会话: " + leaseId);
            }
            TurnLease released = current.release(now);
            leases.put(leaseId, released);
            activeBySession.remove(new SessionKey(tenantId, sessionId));
            return released;
        }
    }

    @Override
    public List<TurnLease> expiredLeases(Instant now) {
        synchronized (lock) {
            List<TurnLease> expired = new ArrayList<>();
            for (TurnLease lease : leases.values()) {
                if (lease.isExpired(now)) {
                    expired.add(lease);
                }
            }
            return expired;
        }
    }

    @Override
    public TurnLease reclaimExpired(String leaseId, Instant now) {
        synchronized (lock) {
            TurnLease current = leases.get(leaseId);
            if (current == null || !current.isExpired(now)) {
                throw new IllegalStateException("租约不存在或未过期，不能回收: " + leaseId);
            }
            TurnLease reclaimed = current.release(now);
            leases.put(leaseId, reclaimed);
            activeBySession.remove(new SessionKey(current.tenantId(), current.sessionId()));
            return reclaimed;
        }
    }

    /** 会话唯一键。 */
    private record SessionKey(String tenantId, String sessionId) {
    }
}
