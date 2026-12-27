package io.github.itaudio.agentplatform.spi.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Fail-Closed 审批与 Turn 租约的领域规则测试。
 */
class AlwaysOnSpiRulesTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-27T12:00:00Z");

    @Test
    @DisplayName("高危审批超时转为 EXPIRED 且不可改判")
    void expiredApprovalIsTerminal() {
        ApprovalRequest pending = approval(NOW.minusSeconds(15), NOW);
        ApprovalRequest expired = pending.expire(NOW);

        assertThat(expired.status()).isEqualTo(ApprovalStatus.EXPIRED);
        assertThat(expired.isEffectiveApproval(NOW)).isFalse();
        assertThat(expired.decidedBy()).isEqualTo(ApprovalRequest.EXPIRED_BY_SYSTEM);
        assertThatThrownBy(() -> expired.approve("alice", "补批", NOW.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("未到期审批仍可批准")
    void pendingApprovalCanBeApprovedBeforeDeadline() {
        ApprovalRequest pending = approval(NOW, NOW.plusSeconds(15));
        ApprovalRequest approved = pending.approve("alice", "同意", NOW.plusSeconds(1));

        assertThat(approved.isEffectiveApproval(NOW.plusSeconds(2))).isTrue();
    }

    @Test
    @DisplayName("用户直接输入触发插队优先级，外部内容不插队")
    void onlyUserDirectGetsInterruptPriority() {
        assertThat(TurnPriority.fromTrust(InboundEventSourceTrust.USER_DIRECT))
                .isEqualTo(TurnPriority.USER_INTERRUPT);
        assertThat(TurnPriority.fromTrust(InboundEventSourceTrust.UNTRUSTED_EXTERNAL))
                .isEqualTo(TurnPriority.NORMAL);
        assertThat(TurnPriority.fromTrust(InboundEventSourceTrust.AGENT_PEER))
                .isEqualTo(TurnPriority.NORMAL);
    }

    @Test
    @DisplayName("租约释放后不再活跃，也不能重复释放")
    void leaseReleaseIsTerminal() {
        TurnLease lease = new TurnLease("lease-1", "ten-1", "sess-1", "ins-1",
                "worker-1", TurnPriority.NORMAL, NOW, NOW.plusSeconds(60), null);

        assertThat(lease.isActive(NOW)).isTrue();
        TurnLease released = lease.release(NOW.plusSeconds(5));
        assertThat(released.isActive(NOW.plusSeconds(5))).isFalse();
        assertThatThrownBy(() -> released.release(NOW.plusSeconds(6)))
                .isInstanceOf(IllegalStateException.class);
    }

    /**
     * 构造一张审批单。
     *
     * @param requestedAt 申请时刻
     * @param expiresAt   到期时刻
     * @return 待审批单
     */
    private static ApprovalRequest approval(Instant requestedAt, Instant expiresAt) {
        return new ApprovalRequest("apr-1", "ten-1", "sess-1", "ins-1", "call-1",
                "payment", ToolRiskLevel.HIGH_RISK, "agent", requestedAt, expiresAt,
                ApprovalStatus.PENDING, null, null, "需要人工批准");
    }
}
