package io.github.itaudio.agentplatform.adapter.execution.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalDecisionConflictException;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL 审批存储。
 *
 * <p>复用 V4 已建立的 {@code agent_hitl_approval} 表 —— 表结构本就是为这一阶段准备的，
 * 再次迁移只会制造两份互相漂移的定义。
 *
 * <p><b>决定冲突靠条件更新识别</b>：
 * {@code WHERE status = 'PENDING'} 让并发的第二个决定影响行数为零，
 * 于是抛出冲突而不是覆盖。
 */
public final class PgApprovalStore implements ApprovalStore {

    /** 表名。 */
    private static final String TABLE = "agent_hitl_approval";

    /** 连接工厂。 */
    private final PgVectorLongTermStore.ConnectionProvider connectionProvider;

    /** 租户解析。 */
    private final TenantResolver tenantResolver;

    /**
     * 构造存储。
     *
     * @param connectionProvider 连接工厂
     * @param tenantResolver     租户解析
     */
    public PgApprovalStore(
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            TenantResolver tenantResolver) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (tenantResolver == null) {
            throw new IllegalArgumentException("租户解析不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.tenantResolver = tenantResolver;
    }

    @Override
    public ApprovalRequest create(ApprovalRequest approval) {
        if (!tenantResolver.currentTenant().equals(approval.tenantId())) {
            throw new IllegalArgumentException("审批单租户与当前租户不一致: " + approval.tenantId());
        }
        String sql = "INSERT INTO " + TABLE
                + " (id, tenant_id, session_id, instruction_id, tool_call_id, tool_id,"
                + " status, requested_at, decided_at, decided_by, decision_note,"
                + " requested_by, risk_level, expires_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, approval.approvalId());
            statement.setString(2, approval.tenantId());
            statement.setString(3, approval.sessionId());
            statement.setString(4, approval.instructionId());
            statement.setString(5, approval.toolCallId());
            statement.setString(6, approval.toolId());
            statement.setString(7, approval.status().name());
            statement.setTimestamp(8, Timestamp.from(approval.requestedAt()));
            statement.setTimestamp(9, approval.decidedAt() == null
                    ? null : Timestamp.from(approval.decidedAt()));
            statement.setString(10, approval.decidedBy());
            statement.setString(11, approval.decisionNote());
            statement.setString(12, approval.requestedBy());
            statement.setString(13, approval.riskLevel().name());
            statement.setTimestamp(14, Timestamp.from(approval.expiresAt()));
            statement.executeUpdate();
            return approval;
        } catch (SQLException exception) {
            if (isUniqueViolation(exception)) {
                throw new IllegalArgumentException(
                        "该调用已有待审批的审批单或标识重复: " + approval.toolCallId(), exception);
            }
            throw new IllegalStateException("创建审批单失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<ApprovalRequest> find(String approvalId) {
        String sql = "SELECT * FROM " + TABLE + " WHERE id = ? AND tenant_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, approvalId);
            statement.setString(2, tenantResolver.currentTenant());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询审批单失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<ApprovalRequest> findLatestByToolCall(String toolCallId) {
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tool_call_id = ? AND tenant_id = ? ORDER BY requested_at DESC LIMIT 1";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, toolCallId);
            statement.setString(2, tenantResolver.currentTenant());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询审批单失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public ApprovalRequest saveDecision(ApprovalRequest approval) {
        // 条件更新：只有仍处于待审批时才写得进去。
        String sql = "UPDATE " + TABLE
                + " SET status = ?, decided_at = ?, decided_by = ?, decision_note = ?"
                + " WHERE id = ? AND tenant_id = ? AND status = 'PENDING'";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, approval.status().name());
            statement.setTimestamp(2, approval.decidedAt() == null
                    ? null : Timestamp.from(approval.decidedAt()));
            statement.setString(3, approval.decidedBy());
            statement.setString(4, approval.decisionNote());
            statement.setString(5, approval.approvalId());
            statement.setString(6, tenantResolver.currentTenant());
            int updated = statement.executeUpdate();
            if (updated != 1) {
                throw new ApprovalDecisionConflictException(
                        approval.approvalId(),
                        "审批单已被他人决定或不存在，不得覆盖");
            }
            return approval;
        } catch (SQLException exception) {
            throw new IllegalStateException("保存审批决定失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<ApprovalRequest> listPending(Instant now, int limit) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tenant_id = ? AND status = 'PENDING'"
                + " ORDER BY requested_at LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setInt(2, limit);
            try (ResultSet rows = statement.executeQuery()) {
                List<ApprovalRequest> pending = new ArrayList<>();
                while (rows.next()) {
                    ApprovalRequest approval = read(rows);
                    // 过期由当前时刻计算：表里没有「过期」状态可依赖。
                    if (!approval.isExpired(now)) {
                        pending.add(approval);
                    }
                }
                return List.copyOf(pending);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询待审批失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 行 → 审批单。
     *
     * <p>所有字段都来自库里的真实列（V6 补齐了风险级别、期限与请求人）：
     * 不在这里「还原」默认值，否则过期判断就成了猜出来的。
     *
     * @param rows 结果行
     * @return 审批单
     * @throws SQLException 读取失败
     */
    private static ApprovalRequest read(ResultSet rows) throws SQLException {
        Timestamp decidedAt = rows.getTimestamp("decided_at");
        Timestamp requestedAt = rows.getTimestamp("requested_at");
        Timestamp expiresAt = rows.getTimestamp("expires_at");
        return new ApprovalRequest(
                rows.getString("id"),
                rows.getString("tenant_id"),
                rows.getString("session_id"),
                rows.getString("instruction_id"),
                rows.getString("tool_call_id"),
                rows.getString("tool_id"),
                ToolRiskLevel.valueOf(rows.getString("risk_level")),
                rows.getString("requested_by"),
                requestedAt.toInstant(),
                expiresAt.toInstant(),
                ApprovalStatus.valueOf(rows.getString("status")),
                rows.getString("decided_by"),
                decidedAt == null ? null : decidedAt.toInstant(),
                rows.getString("decision_note"));
    }

    /**
     * 是否唯一约束冲突。
     *
     * @param exception 异常
     * @return 冲突返回 {@code true}
     */
    private static boolean isUniqueViolation(SQLException exception) {
        // PostgreSQL 的唯一约束错误码。
        return "23505".equals(exception.getSQLState());
    }
}
