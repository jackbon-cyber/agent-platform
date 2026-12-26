package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore;
import io.github.itaudio.agentplatform.spi.governance.store.SessionRevisionConflictException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 进程内会话存储 —— 本期默认的 {@link AgentSessionStore} 实现。
 *
 * <p><b>并发控制在本层实现</b>：每个会话一把锁，
 * 同一会话的并发请求被串行化 —— 这是"会话状态不错乱"的根据。
 *
 * <p><b>两种并发策略</b>，由配置的等待时间决定：
 * <ul>
 *   <li>等待时间为正 —— 后到的请求<b>等待</b>前一个释放轮次，然后继续；</li>
 *   <li>等待时间不大于零 —— 后到的请求<b>立即被拒绝</b>。</li>
 * </ul>
 * 两者都保证"同一时刻至多一个请求在修改会话状态"。
 *
 * <p><b>租户过滤强制注入</b>：所有读操作按当前上下文过滤。
 */
public final class InMemoryAgentSessionStore implements AgentSessionStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 会话标识 → 会话实体。 */
    private final Map<String, AgentSession> sessions = new LinkedHashMap<>();

    /** 会话标识 → 该会话的轮次锁。 */
    private final ConcurrentMap<String, ReentrantLock> turnLocks = new ConcurrentHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryAgentSessionStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized AgentSession create(AgentSession session) {
        String tenantId = tenantFilter.currentTenant();
        AgentSession scoped = new AgentSession(
                tenantId, session.sessionId(), session.agentName(), session.version(),
                session.userId(), session.state(), session.createdAt(), session.terminatedAt(),
                session.revision());
        sessions.put(scoped.sessionId(), scoped);
        return scoped;
    }

    @Override
    public synchronized Optional<AgentSession> find(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        AgentSession session = sessions.get(sessionId);
        if (session == null) {
            return Optional.empty();
        }
        // 跨租户会话一律不返回 —— 与"查不到"不可区分。
        if (!tenantFilter.inCurrentTenant(session.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(session);
    }

    @Override
    public synchronized AgentSession update(AgentSession session, long expectedRevision) {
        String tenantId = tenantFilter.currentTenant();
        AgentSession existing = sessions.get(session.sessionId());
        if (existing == null || !tenantFilter.inCurrentTenant(existing.tenantId())) {
            // 不存在与跨租户不可区分 —— 与 find 的口径一致。
            throw new SessionRevisionConflictException(
                    session.sessionId(), expectedRevision, -1L);
        }
        if (existing.revision() != expectedRevision) {
            // 版本不匹配：拒绝写入，且绝不改动库中数据。
            throw new SessionRevisionConflictException(
                    session.sessionId(), expectedRevision, existing.revision());
        }
        AgentSession scoped = new AgentSession(
                tenantId, session.sessionId(), session.agentName(), session.version(),
                session.userId(), session.state(), session.createdAt(), session.terminatedAt(),
                session.revision());
        sessions.put(scoped.sessionId(), scoped);
        return scoped;
    }

    @Override
    public synchronized List<AgentSession> listAll() {
        String tenantId = tenantFilter.currentTenant();
        List<AgentSession> result = new ArrayList<>();
        for (AgentSession session : sessions.values()) {
            if (tenantId.equals(session.tenantId())) {
                result.add(session);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public boolean tryAcquireTurn(String sessionId, long waitMillis) {
        if (sessionId == null || sessionId.isBlank()) {
            return false;
        }
        ReentrantLock lock = turnLocks.computeIfAbsent(sessionId, ignored -> new ReentrantLock());
        if (waitMillis > 0) {
            try {
                // 有界等待：等待超时则拒绝，不无限期挂起调用方。
                return lock.tryLock(waitMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return lock.tryLock();
    }

    @Override
    public void releaseTurn(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        ReentrantLock lock = turnLocks.get(sessionId);
        if (lock != null && lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }
}
