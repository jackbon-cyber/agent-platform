package io.github.itaudio.agentplatform.adapter.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolInvocation;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalGate;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审批门禁与幂等边界的衔接守卫。
 *
 * <p>守的是「批准不等于可以执行两次」：
 * 人批准的是「这件事该做」，不是「可以做两次」。
 */
class ApprovalAndIdempotencyIntegrationTest {

    /** 固定时钟。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    /** 起点。 */
    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    @Test
    @DisplayName("批准两次仍只真实调用一次")
    void approvalTwiceStillInvokesOnce() {
        InMemoryExecutionStore executionStore = new InMemoryExecutionStore("tenant-1");
        IdempotentInvocation boundary = new IdempotentInvocation(
                new InMemoryExecutionUnitAdapter(executionStore), CLOCK);
        InMemoryApprovalStore approvalStore = new InMemoryApprovalStore("tenant-1");
        AtomicInteger realCalls = new AtomicInteger();
        ExecutionContext context = new ExecutionContext("tenant-1", "session-1", "ins-1");
        ToolInvocation invocation = new ToolInvocation("step-1", "tool-email", "{}", null);

        ApprovalRequest approval = approvalStore.create(new ApprovalRequest(
                "ap-1", "tenant-1", "session-1", "ins-1", "rec-1", "tool-email",
                ToolRiskLevel.REQUIRES_APPROVAL, "agent-x", T0, T0.plusSeconds(3600),
                ApprovalStatus.PENDING, null, null, null));
        approvalStore.saveDecision(approval.approve("ops-admin", "同意", T0));

        for (int attempt = 0; attempt < 2; attempt++) {
            boolean allowed = ApprovalGate.allows(approvalStore.find("ap-1").orElseThrow(), T0);
            assertThat(allowed).isTrue();
            if (allowed) {
                boundary.invoke(context, invocation, call -> {
                    realCalls.incrementAndGet();
                    return "{\"sent\":true}";
                }, key -> "rec-1");
            }
        }

        assertThat(realCalls.get())
                .as("批准不破防重：外部副作用仍只发生一次")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("未批准时边界根本不该被调用")
    void unapprovedIsNeverInvoked() {
        InMemoryApprovalStore approvalStore = new InMemoryApprovalStore("tenant-1");
        AtomicInteger realCalls = new AtomicInteger();

        ApprovalRequest pending = approvalStore.create(new ApprovalRequest(
                "ap-2", "tenant-1", "session-1", "ins-1", "rec-2", "tool-email",
                ToolRiskLevel.REQUIRES_APPROVAL, "agent-x", T0, T0.plusSeconds(3600),
                ApprovalStatus.PENDING, null, null, null));

        if (ApprovalGate.allows(pending, T0)) {
            realCalls.incrementAndGet();
        }

        assertThat(realCalls.get()).isZero();
        assertThat(ApprovalGate.denialReason(pending, T0)).contains("尚未决定");
    }
}
