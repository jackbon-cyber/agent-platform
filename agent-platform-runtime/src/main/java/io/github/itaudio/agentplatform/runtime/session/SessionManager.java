package io.github.itaudio.agentplatform.runtime.session;

import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import io.github.itaudio.agentplatform.spi.governance.SessionEventType;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore;
import io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;

/**
 * 会话生命周期管理器 —— 创建、续用、查询、终止与事件记录。
 *
 * <p><b>为什么会话管理在 runtime 而不是 server</b>：
 * 会话是运行期概念，与"跑在 Spring 里还是跑在嵌入式进程里"无关。
 * 放在 runtime，业务方无论用 Starter（Spring）还是直接嵌 runtime，
 * 拿到的会话语义完全一致。
 *
 * <p><b>并发控制的落点</b>：轮次占用由 {@link AgentSessionStore} 实现
 * （同一会话至多一个持有者），本类只负责"拿不到轮次就给出可区分的错误"。
 * 这样并发语义随存储实现走 —— 换成数据库实现时，行锁/乐观锁自然生效，
 * 业务代码<b>一行不改</b>。
 *
 * <p><b>租户标识来自 {@link TenantResolver}</b>：
 * 会话实体强制携带租户标识，而租户标识<b>只</b>由解析器给出 ——
 * 业务代码没有传入租户的机会。
 */
public final class SessionManager {

    /** 会话存储。 */
    private final AgentSessionStore sessionStore;

    /** 事件存储。 */
    private final SessionEventStore eventStore;

    /** 事件流。 */
    private final SessionEventStream eventStream;

    /** 会话标识生成器。 */
    private final Supplier<String> sessionIdGenerator;

    /** 租户解析器 —— 租户标识的唯一来源。 */
    private final TenantResolver tenantResolver;

    /** 时钟。 */
    private final Clock clock;

    /** 取轮次时的最长等待毫秒数；小于等于零表示不等待，直接拒绝。 */
    private final long turnWaitMillis;

    /** 治理面审计出口 —— 运行期动作经此进入审计中心。 */
    private final GovernanceAuditRecorder auditRecorder;

    /**
     * 构造会话管理器。
     *
     * @param sessionStore       会话存储
     * @param eventStore         事件存储
     * @param eventStream        事件流
     * @param sessionIdGenerator 会话标识生成器
     * @param tenantResolver     租户解析器
     * @param clock              时钟
     * @param turnWaitMillis     取轮次的最长等待毫秒数
     */
    public SessionManager(
            AgentSessionStore sessionStore,
            SessionEventStore eventStore,
            SessionEventStream eventStream,
            Supplier<String> sessionIdGenerator,
            TenantResolver tenantResolver,
            Clock clock,
            long turnWaitMillis) {
        this(sessionStore, eventStore, eventStream, sessionIdGenerator,
                tenantResolver, clock, turnWaitMillis, null);
    }

    /**
     * 构造会话管理器 —— 带治理面审计出口。
     *
     * <p><b>为什么审计出口可选</b>：会话管理是运行期概念，
     * 嵌入式使用（不经 server 模块）时未必装配审计中心。
     * 未装配时运行期动作<b>不记审计</b>，但会话事件流照常工作 ——
     * 审计是治理面能力，不该成为会话生命周期的硬依赖。
     *
     * @param sessionStore       会话存储
     * @param eventStore         事件存储
     * @param eventStream        事件流
     * @param sessionIdGenerator 会话标识生成器
     * @param tenantResolver     租户解析器
     * @param clock              时钟
     * @param turnWaitMillis     取轮次的最长等待毫秒数
     * @param auditRecorder      治理面审计出口；可为 {@code null}（不记审计）
     */
    public SessionManager(
            AgentSessionStore sessionStore,
            SessionEventStore eventStore,
            SessionEventStream eventStream,
            Supplier<String> sessionIdGenerator,
            TenantResolver tenantResolver,
            Clock clock,
            long turnWaitMillis,
            GovernanceAuditRecorder auditRecorder) {
        this.sessionStore = sessionStore;
        this.eventStore = eventStore;
        this.eventStream = eventStream;
        this.sessionIdGenerator = sessionIdGenerator;
        this.tenantResolver = tenantResolver;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.turnWaitMillis = turnWaitMillis;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 创建一个会话。
     *
     * <p>新会话绑定到<b>具体的智能体与版本</b> ——
     * 即便智能体后续发布新版本，既有会话仍续用原版本。
     *
     * @param agentName 智能体名称
     * @param version   智能体版本
     * @param userId    主体标识
     * @return 创建后的会话实体
     */
    public AgentSession create(String agentName, String version, String userId) {
        Instant now = Instant.now(clock);
        String sessionId = sessionIdGenerator.get();
        AgentSession session = new AgentSession(
                tenantResolver.currentTenant(), sessionId, agentName, version, userId,
                SessionState.ACTIVE, now, null, AgentSession.INITIAL_REVISION);
        AgentSession created = sessionStore.create(session);
        record(created, SessionEventType.SESSION_CREATED, "会话已创建");
        return created;
    }

    /**
     * 续用一个会话。
     *
     * <p><b>保留此前上下文与事件</b>：续用不重置任何历史，
     * 只在事件流中追加一条 {@code SESSION_RESUMED} 记录。
     *
     * @param sessionId 会话标识
     * @return 续用后的会话实体
     * @throws SessionNotFoundException 会话不存在时抛出
     * @throws SessionTerminatedException 会话已终止时抛出
     */
    public AgentSession resume(String sessionId) {
        AgentSession session = requireActive(sessionId);
        record(session, SessionEventType.SESSION_RESUMED, "会话已续用");
        return session;
    }

    /**
     * 查询会话。
     *
     * @param sessionId 会话标识
     * @return 会话实体；不存在时为空
     */
    public Optional<AgentSession> find(String sessionId) {
        return sessionStore.find(sessionId);
    }

    /**
     * 终止一个会话。
     *
     * <p>终止是<b>单向</b>的：此后该会话拒绝新输入，
     * 且状态不再回到 {@code ACTIVE}。
     *
     * @param sessionId 会话标识
     * @return 终止后的会话实体
     * @throws SessionNotFoundException 会话不存在时抛出
     */
    public AgentSession terminate(String sessionId) {
        AgentSession session = sessionStore.find(sessionId)
                .orElseThrow(() -> new SessionNotFoundException(sessionId));
        if (session.isTerminal()) {
            return session;
        }
        AgentSession terminated = session.terminatedCopy(Instant.now(clock));
        // 带版本条件更新：并发方已改过则抛出冲突，绝不覆盖。
        AgentSession updated = sessionStore.update(terminated, session.revision());
        record(updated, SessionEventType.SESSION_TERMINATED, "会话已终止");
        eventStream.close(sessionId);
        return updated;
    }

    /**
     * 列出某会话的全部事件，按序号升序。
     *
     * @param sessionId 会话标识
     * @return 事件列表（含此前全部事件）
     */
    public List<SessionEvent> events(String sessionId) {
        return eventStore.listBySession(sessionId);
    }

    /**
     * 订阅某会话的事件流。
     *
     * @param sessionId 会话标识
     * @return 事件流
     */
    public Flux<SessionEvent> eventStream(String sessionId) {
        return eventStream.stream(sessionId);
    }

    /**
     * 在会话上执行一段逻辑，保证同一会话的并发请求被串行化。
     *
     * <p><b>并发语义</b>：轮次由存储层保证"至多一个持有者"；
     * 拿不到轮次时按配置的等待时间等待，超时则拒绝 —
     * 两种行为都不会让会话状态错乱。
     *
     * @param sessionId 会话标识
     * @param action    要执行的逻辑
     * @param <T>       返回类型
     * @return 逻辑的返回值
     * @throws SessionNotFoundException 会话不存在时抛出
     * @throws SessionTerminatedException 会话已终止时抛出
     * @throws SessionBusyException 等待超时仍拿不到轮次时抛出
     */
    public <T> T withTurn(String sessionId, Supplier<T> action) {
        requireActive(sessionId);
        if (!sessionStore.tryAcquireTurn(sessionId, turnWaitMillis)) {
            throw new SessionBusyException(sessionId);
        }
        try {
            return action.get();
        } finally {
            sessionStore.releaseTurn(sessionId);
        }
    }

    /**
     * 记录一条会话事件。
     *
     * <p><b>运行期动作同时进治理面审计</b>：工具调用、权限拒绝与运行失败
     * 这三类会话事件，9.9 要求它们出现在审计中心里。
     * 因此这里在写会话事件流的同时，按事件类型落到治理面审计 ——
     * 不是「测试里手工注入审计」，而是<b>平台行为本身</b>产生审计。
     *
     * @param session 会话实体
     * @param type    事件类型
     * @param payload 事件载荷
     */
    public void record(AgentSession session, SessionEventType type, String payload) {
        long sequence = eventStore.nextSequence(session.sessionId());
        SessionEvent event = new SessionEvent(
                session.tenantId(), session.sessionId(), sequence, type, payload, Instant.now(clock));
        eventStore.append(event);
        eventStream.publish(event);
        auditRuntimeAction(session, type, payload);
    }

    /**
     * 把运行期会话事件映射为治理面审计。
     *
     * <p><b>映射口径</b>：
     * <ul>
     *   <li>{@code TOOL_INVOKED} → {@link AuditAction#TOOL_INVOKED}；</li>
     *   <li>{@code PERMISSION_DENIED} → {@link AuditAction#PERMISSION_DENIED}（结果 DENIED）；</li>
     *   <li>{@code RUN_FAILED} → {@link AuditAction#RUN_FAILED}（结果 FAILURE）。</li>
     * </ul>
     * 其余事件类型不构成治理面的受审计动作 ——
     * 会话创建与终止属于会话生命周期，不是 9.9 列举的六类动作。
     *
     * @param session 会话实体
     * @param type    事件类型
     * @param payload 事件载荷
     */
    private void auditRuntimeAction(AgentSession session, SessionEventType type, String payload) {
        if (auditRecorder == null) {
            return;
        }
        AuditAction action;
        AuditResult result;
        switch (type) {
            case TOOL_INVOKED -> {
                action = AuditAction.TOOL_INVOKED;
                result = AuditResult.SUCCESS;
            }
            case PERMISSION_DENIED -> {
                action = AuditAction.PERMISSION_DENIED;
                result = AuditResult.DENIED;
            }
            case RUN_FAILED -> {
                action = AuditAction.RUN_FAILED;
                result = AuditResult.FAILURE;
            }
            default -> {
                return;
            }
        }
        auditRecorder.record(session.userId(), action, session.agentName(), result, payload);
    }

    /**
     * 取出会话并校验其仍可接受输入。
     *
     * @param sessionId 会话标识
     * @return 活跃会话实体
     * @throws SessionNotFoundException 会话不存在时抛出
     * @throws SessionTerminatedException 会话已终止时抛出
     */
    private AgentSession requireActive(String sessionId) {
        AgentSession session = sessionStore.find(sessionId)
                .orElseThrow(() -> new SessionNotFoundException(sessionId));
        if (session.state() != SessionState.ACTIVE) {
            throw new SessionTerminatedException(sessionId);
        }
        return session;
    }
}
