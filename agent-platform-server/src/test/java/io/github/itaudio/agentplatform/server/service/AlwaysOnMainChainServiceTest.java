package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryUserDeliveryStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 常驻 Agent P0 主链路服务的单元测试。
 */
class AlwaysOnMainChainServiceTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    /** 租户。 */
    private static final String TENANT = "ten-1";

    @Test
    @DisplayName("重复事件只触发一次 Turn；同会话第二事件排队")
    void duplicateAndSingleTurnLease() {
        Fixture fixture = new Fixture(NOW);
        InboundEvent event = fixture.event("evt-1", "sess-1", InboundEventSourceTrust.USER_DIRECT);

        AlwaysOnMainChainService.EventHandlingResult first = fixture.service.handleEvent(event);
        AlwaysOnMainChainService.EventHandlingResult duplicate = fixture.service.handleEvent(event);
        AlwaysOnMainChainService.EventHandlingResult second = fixture.service.handleEvent(
                fixture.event("evt-2", "sess-1", InboundEventSourceTrust.UNTRUSTED_EXTERNAL));

        assertThat(first.outcome()).isEqualTo("STARTED");
        assertThat(duplicate.outcome()).isEqualTo("DUPLICATE");
        assertThat(second.outcome()).isEqualTo("QUEUED");
        assertThat(fixture.service.activeLease(TENANT, "sess-1")).isPresent();
    }

    @Test
    @DisplayName("高危工具 15 秒未批则 Fail-Closed 阻塞，工具执行器不被调用")
    void highRiskToolBlockedWhenApprovalExpires() {
        Fixture fixture = new Fixture(NOW);
        InboundEvent event = fixture.event("evt-high", "sess-high", InboundEventSourceTrust.USER_DIRECT);
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();
        AtomicInteger executions = new AtomicInteger();

        AlwaysOnMainChainService.ToolExecutionOutcome blocked = fixture.service.invokeTool(
                event, lease.leaseId(), "step-pay", "payment", "delete-order",
                "{\"amount\":100}", args -> {
                    executions.incrementAndGet();
                    return "{\"paid\":true}";
                });
        assertThat(executions.get()).isZero();
        assertThat(blocked.record().status()).isEqualTo(ToolCallStatus.RUNNING);

        // 15 秒内人工批准，重放同一稳定调用键即可放行。
        String approvalId = "apr-" + event.eventId() + "-" + blocked.record().recordId();
        fixture.service.invokeTool(event, lease.leaseId(), "step-pay", "payment",
                "delete-order", "{\"amount\":100}", args -> "unused");
        fixture.approvalService.approve(approvalId, "alice", "同意");
        AlwaysOnMainChainService.ToolExecutionOutcome approved = fixture.service.invokeTool(
                event, lease.leaseId(), "step-pay", "payment", "delete-order",
                "{\"amount\":100}", args -> {
                    executions.incrementAndGet();
                    return "{\"paid\":true}";
                });
        assertThat(executions.get()).isEqualTo(1);
        assertThat(approved.output()).isEqualTo("{\"paid\":true}");
    }

    @Test
    @DisplayName("SendToUser 序号单调且按缺号重拉，租约释放后新事件可启动")
    void sendToUserSequenceAndRelease() {
        Fixture fixture = new Fixture(NOW);
        InboundEvent first = fixture.event("evt-a", "sess-a", InboundEventSourceTrust.USER_DIRECT);
        TurnLease lease = fixture.service.handleEvent(first).lease().orElseThrow();

        UserDelivery d1 = fixture.service.sendToUser(first, lease.leaseId(), "dlv-1", "一");
        UserDelivery d1Replay = fixture.service.sendToUser(first, lease.leaseId(), "dlv-1", "一");
        UserDelivery d2 = fixture.service.sendToUser(first, lease.leaseId(), "dlv-2", "二");
        assertThat(d1Replay.sequence()).isEqualTo(d1.sequence());
        assertThat(d2.sequence()).isEqualTo(d1.sequence() + 1);
        List<UserDelivery> gap = fixture.service.messages(TENANT, "sess-a", d1.sequence(), 10);
        assertThat(gap).extracting(UserDelivery::eventId).containsExactly("dlv-2");

        fixture.service.releaseLease(first, lease.leaseId());
        InboundEvent next = fixture.event("evt-b", "sess-a", InboundEventSourceTrust.USER_DIRECT);
        assertThat(fixture.service.handleEvent(next).outcome()).isEqualTo("STARTED");
    }

    @Test
    @DisplayName("无活跃租约时出口与工具调用均被拒绝")
    void noLeaseRejectsToolAndDelivery() {
        Fixture fixture = new Fixture(NOW);
        InboundEvent event = fixture.event("evt-x", "sess-x", InboundEventSourceTrust.USER_DIRECT);

        assertThatThrownBy(() -> fixture.service.sendToUser(event, "lease-missing", "dlv-x", "hi"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> fixture.service.invokeTool(event, "lease-missing",
                "step-1", "search", "query", "{}", args -> "{}"))
                .isInstanceOf(IllegalStateException.class);
    }

    /** 测试夹具。 */
    private static final class Fixture {

        /** 主链路服务。 */
        private final AlwaysOnMainChainService service;

        /** 审批服务。 */
        private final ApprovalService approvalService;

        /** 构造夹具。 */
        private Fixture(Instant now) {
            TenantFilter tenantFilter = new TenantFilter(() -> TENANT);
            Clock clock = Clock.fixed(now, ZoneOffset.UTC);
            InMemoryExecutionUnitAdapter executionUnit =
                    new InMemoryExecutionUnitAdapter(
                            new io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore(TENANT));
            approvalService = new ApprovalService(
                    new InMemoryApprovalStore(TENANT),
                    new AuditService(new InMemoryAuditEventStore(tenantFilter), tenantFilter, clock),
                    clock);
            service = new AlwaysOnMainChainService(
                    new InMemoryInboundEventStore(), new InMemoryTurnLeaseStore(),
                    new InMemoryUserDeliveryStore(), executionUnit, approvalService, clock);
        }

        /**
         * 构造事件。
         *
         * @param eventId 事件标识
         * @param sessionId 会话标识
         * @param trust 来源可信度
         * @return 渠道事件
         */
        private InboundEvent event(String eventId, String sessionId, InboundEventSourceTrust trust) {
            return new InboundEvent(eventId, TENANT, "web", eventId, sessionId,
                    trust, "{\"text\":\"目标\"}", NOW);
        }
    }
}
