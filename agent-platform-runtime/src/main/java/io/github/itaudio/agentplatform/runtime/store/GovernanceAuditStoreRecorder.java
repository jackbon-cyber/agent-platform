package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import java.time.Clock;
import java.time.Instant;

/**
 * 治理面审计记录器 —— 把运行期动作写入审计事件存储。
 *
 * <p><b>为什么在 runtime 而不在 server</b>：审计中心<b>服务</b>（检索、计数、
 * 与 REST 层对接）落在 server 模块，而<b>写入</b>这一半必须能被 runtime 使用 ——
 * 运行期动作发生在 runtime 里。
 * 本类承担写入职责，server 的 {@code AuditService} 承担检索与脱敏。
 *
 * <p><b>脱敏口径</b>：脱敏闸门在 server 侧的
 * {@code CredentialLeakGuard}，本类<b>不做</b>脱敏 ——
 * 嵌入式使用（不经 server）时没有凭据托管服务，也就没有凭据会流进审计；
 * 经 server 使用时，{@code AuditService} 才是真正的写入端。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型。
 */
public final class GovernanceAuditStoreRecorder implements GovernanceAuditRecorder {

    /** 审计事件存储。 */
    private final AuditEventStore auditEventStore;

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造审计记录器。
     *
     * @param auditEventStore 审计事件存储
     * @param tenantFilter    租户过滤守卫
     * @param clock           时钟
     */
    public GovernanceAuditStoreRecorder(
            AuditEventStore auditEventStore, TenantFilter tenantFilter, Clock clock) {
        this.auditEventStore = auditEventStore;
        this.tenantFilter = tenantFilter;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @Override
    public void record(
            String actor, AuditAction action, String target, AuditResult result, String detail) {
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("审计操作主体不能为空");
        }
        if (action == null) {
            throw new IllegalArgumentException("审计动作类型不能为空");
        }
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("审计目标对象不能为空");
        }
        if (result == null) {
            throw new IllegalArgumentException("审计执行结果不能为空");
        }
        auditEventStore.append(new AuditEvent(
                tenantFilter.currentTenant(), actor, action, target, result,
                detail, Instant.now(clock)));
    }
}
