package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalDecisionConflictException;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审批 15 秒 Fail-Closed 行为测试。
 */
class ApprovalServiceFailClosedTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    /** 固定租户。 */
    private static final String TENANT = "ten-1";

    @Test
    @DisplayName("高危动作默认 15 秒有效期，到期后计算为 EXPIRED 且不能被补批")
    void highRiskApprovalExpiresInFifteenSeconds() {
        ApprovalStore store = new InMemoryApprovalStore(TENANT);
        ApprovalService service = service(store, Clock.fixed(NOW, ZoneOffset.UTC));

        ApprovalRequest created = service.request(new ApprovalService.RequestCommand(
                "apr-high", TENANT, "sess-1", "ins-1", "call-1", "payment",
                "delete-order", "agent", null, "高危支付"));
        assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(15));

        ApprovalService later = service(store, Clock.fixed(NOW.plusSeconds(16), ZoneOffset.UTC));
        assertThat(later.find("apr-high")).get()
                .extracting(ApprovalRequest::status).isEqualTo(ApprovalStatus.EXPIRED);
        assertThatThrownBy(() -> later.approve("apr-high", "alice", "补批"))
                .isInstanceOf(ApprovalDecisionConflictException.class);
    }

    @Test
    @DisplayName("普通审批仍沿用 1 小时默认有效期")
    void normalApprovalKeepsOneHourTtl() {
        ApprovalService service = service(
                new InMemoryApprovalStore(TENANT), Clock.fixed(NOW, ZoneOffset.UTC));

        ApprovalRequest created = service.request(new ApprovalService.RequestCommand(
                "apr-normal", TENANT, "sess-1", "ins-1", "call-2", "notify_user",
                "send", "agent", null, "普通审批"));
        assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(3600));
    }

    /**
     * 构造审批服务。
     *
     * @param store 审批存储
     * @param clock 时钟
     * @return 审批服务
     */
    private static ApprovalService service(ApprovalStore store, Clock clock) {
        TenantFilter tenantFilter = new TenantFilter(() -> TENANT);
        return new ApprovalService(store, new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, clock), clock);
    }
}
