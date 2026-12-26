package io.github.itaudio.agentplatform.spi.guardrails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审批门禁的守卫。
 *
 * <p>守的是「没有有效批准就不放行」：
 * 这直接决定一个不可撤销的动作会不会被执行。
 */
class ApprovalGateTest {

    /** 申请时刻。 */
    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

    /** 期限内。 */
    private static final Instant WITHIN = T0.plusSeconds(60);

    /** 期限外。 */
    private static final Instant AFTER = T0.plusSeconds(7200);

    @Test
    @DisplayName("没有审批记录不放行")
    void noApprovalDenies() {
        assertThat(ApprovalGate.allows(null, WITHIN)).isFalse();
        assertThat(ApprovalGate.denialReason(null, WITHIN)).contains("必须先申请");
    }

    @Test
    @DisplayName("待审批不放行")
    void pendingDenies() {
        ApprovalRequest pending = request(ApprovalStatus.PENDING);

        assertThat(ApprovalGate.allows(pending, WITHIN)).isFalse();
        assertThat(ApprovalGate.denialReason(pending, WITHIN)).contains("尚未决定");
    }

    @Test
    @DisplayName("已批准且未过期才放行")
    void approvedAndNotExpiredAllows() {
        ApprovalRequest approved = request(ApprovalStatus.PENDING)
                .approve("ops-admin", "已核对工单 A-100", T0.plusSeconds(10));

        assertThat(ApprovalGate.allows(approved, WITHIN)).isTrue();
        assertThat(ApprovalGate.denialReason(approved, WITHIN)).isEmpty();
    }

    @Test
    @DisplayName("过期批准不放行")
    void expiredApprovalDenies() {
        ApprovalRequest approved = request(ApprovalStatus.PENDING)
                .approve("ops-admin", "已核对", T0.plusSeconds(10));

        assertThat(approved.isExpired(AFTER)).isTrue();
        assertThat(ApprovalGate.allows(approved, AFTER))
                .as("过期后必须重新申请")
                .isFalse();
        assertThat(ApprovalGate.denialReason(approved, AFTER)).contains("过期");
        // 记录本身保持原样：审计仍能看到它曾经获批。
        assertThat(approved.status()).isEqualTo(ApprovalStatus.APPROVED);
    }

    @Test
    @DisplayName("已拒绝不放行且带理由")
    void rejectedDeniesWithReason() {
        ApprovalRequest rejected = request(ApprovalStatus.PENDING)
                .reject("ops-admin", "工单信息不完整", T0.plusSeconds(10));

        assertThat(ApprovalGate.allows(rejected, WITHIN)).isFalse();
        assertThat(ApprovalGate.denialReason(rejected, WITHIN)).contains("工单信息不完整");
    }

    @Test
    @DisplayName("决定不可逆：批准后不能改判拒绝")
    void approvedCannotBeRejected() {
        ApprovalRequest approved = request(ApprovalStatus.PENDING)
                .approve("ops-admin", "同意", T0.plusSeconds(10));

        assertThatThrownBy(() -> approved.reject("other", "反悔了", T0.plusSeconds(20)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可改判");
    }

    @Test
    @DisplayName("决定不可逆：拒绝后不能改判批准")
    void rejectedCannotBeApproved() {
        ApprovalRequest rejected = request(ApprovalStatus.PENDING)
                .reject("ops-admin", "不同意", T0.plusSeconds(10));

        assertThatThrownBy(() -> rejected.approve("other", "再想想", T0.plusSeconds(20)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可改判");
    }

    @Test
    @DisplayName("拒绝必须说明理由")
    void rejectRequiresReason() {
        ApprovalRequest pending = request(ApprovalStatus.PENDING);

        assertThatThrownBy(() -> pending.reject("ops-admin", " ", T0.plusSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("理由");
    }

    @Test
    @DisplayName("已决定的记录必须带决定人与时刻")
    void decidedRecordRequiresAuditFields() {
        assertThatThrownBy(() -> new ApprovalRequest(
                "ap-1", "tenant-1", "session-1", "ins-1", "rec-1", "tool-email",
                ToolRiskLevel.REQUIRES_APPROVAL, "agent-x", T0, T0.plusSeconds(3600),
                ApprovalStatus.APPROVED, null, null, "同意"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("决定人");
    }

    @Test
    @DisplayName("风险分级集中且可解释")
    void riskLevelsAreCentralizedAndExplained() {
        assertThat(RiskRule.levelOf("tool-email", "send"))
                .isEqualTo(ToolRiskLevel.REQUIRES_APPROVAL);
        assertThat(RiskRule.levelOf("tool-payment", "refund"))
                .as("不可撤销动作是高危")
                .isEqualTo(ToolRiskLevel.HIGH_RISK);
        assertThat(RiskRule.levelOf("tool-orders", "read"))
                .isEqualTo(ToolRiskLevel.READ_ONLY);
        assertThat(RiskRule.levelOf("tool-unknown", null))
                .as("认不出来的默认需审批，而不是放行")
                .isEqualTo(ToolRiskLevel.REQUIRES_APPROVAL);

        assertThat(RiskRule.reasonOf("tool-payment", "refund")).contains("不可撤销");
        assertThat(RiskRule.reasonOf("tool-orders", "read")).contains("只读");
    }

    /**
     * 构造审批单。
     *
     * @param status 状态
     * @return 审批单
     */
    private static ApprovalRequest request(ApprovalStatus status) {
        boolean decided = status.isDecided();
        return new ApprovalRequest(
                "ap-1", "tenant-1", "session-1", "ins-1", "rec-1", "tool-email",
                ToolRiskLevel.REQUIRES_APPROVAL, "agent-x", T0, T0.plusSeconds(3600),
                status,
                decided ? "seed" : null,
                decided ? T0 : null,
                decided ? "seed" : null);
    }
}
