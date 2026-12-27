package io.github.itaudio.agentplatform.adapter.alwayson.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnPriority;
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
 * Turn 租约的 PostgreSQL 实现。
 *
 * <p><b>原子独占</b>：部分唯一索引 {@code uk_turn_lease_active_session}
 * 保证同一会话同时只有一条未释放租约；捕获唯一冲突后回读活跃租约并拒绝抢占。
 */
public final class PgTurnLeaseStore implements TurnLeaseStore {

    /** 表名。 */
    private static final String TABLE = "agent_turn_lease";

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
    public PgTurnLeaseStore(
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
    public Optional<TurnLease> activeLease(String tenantId, String sessionId, Instant now) {
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tenant_id = ? AND session_id = ? AND released_at IS NULL";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantId);
            statement.setString(2, sessionId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Optional.empty();
                }
                TurnLease lease = read(rows);
                return lease.isActive(now) ? Optional.of(lease) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询活跃租约失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public TurnLease acquire(TurnLease lease, Instant now) {
        if (lease == null || now == null) {
            throw new IllegalArgumentException("租约与当前时刻均不能为空");
        }
        if (!tenantResolver.currentTenant().equals(lease.tenantId())) {
            throw new IllegalArgumentException("租约租户与当前租户不一致: " + lease.tenantId());
        }
        // 若旧租约已过期，先由唯一索引之外的安全回收释放，再尝试获取。
        activeLease(lease.tenantId(), lease.sessionId(), now)
                .filter(existing -> existing.isExpired(now))
                .ifPresent(existing -> reclaimExpired(existing.leaseId(), now));
        String sql = "INSERT INTO " + TABLE
                + " (id, tenant_id, session_id, instruction_id, owner, priority,"
                + " acquired_at, expires_at, released_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, lease.leaseId());
            statement.setString(2, lease.tenantId());
            statement.setString(3, lease.sessionId());
            statement.setString(4, lease.instructionId());
            statement.setString(5, lease.owner());
            statement.setString(6, lease.priority().name());
            statement.setTimestamp(7, Timestamp.from(lease.acquiredAt()));
            statement.setTimestamp(8, Timestamp.from(lease.expiresAt()));
            statement.executeUpdate();
            return lease;
        } catch (SQLException exception) {
            if (PgUniqueViolation.isUniqueViolation(exception)) {
                throw new IllegalStateException("会话已有活跃租约: " + lease.sessionId(), exception);
            }
            throw new IllegalStateException("获取租约失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public TurnLease release(String tenantId, String sessionId, String leaseId, Instant now) {
        String sql = "UPDATE " + TABLE
                + " SET released_at = ?"
                + " WHERE id = ? AND tenant_id = ? AND session_id = ? AND released_at IS NULL";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setString(2, leaseId);
            statement.setString(3, tenantId);
            statement.setString(4, sessionId);
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("租约不存在或已释放: " + leaseId);
            }
            return findById(leaseId).orElseThrow();
        } catch (SQLException exception) {
            throw new IllegalStateException("释放租约失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<TurnLease> expiredLeases(Instant now) {
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tenant_id = ? AND released_at IS NULL AND expires_at < ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setTimestamp(2, Timestamp.from(now));
            List<TurnLease> result = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(read(rows));
                }
            }
            return List.copyOf(result);
        } catch (SQLException exception) {
            throw new IllegalStateException("查询过期租约失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public TurnLease reclaimExpired(String leaseId, Instant now) {
        String sql = "UPDATE " + TABLE
                + " SET released_at = ?"
                + " WHERE id = ? AND tenant_id = ? AND released_at IS NULL AND expires_at < ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(now));
            statement.setString(2, leaseId);
            statement.setString(3, tenantResolver.currentTenant());
            statement.setTimestamp(4, Timestamp.from(now));
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("租约不存在或未过期，不能回收: " + leaseId);
            }
            return findById(leaseId).orElseThrow();
        } catch (SQLException exception) {
            throw new IllegalStateException("回收过期租约失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 按标识查询租约。
     *
     * @param leaseId 租约标识
     * @return 租约；不存在时为空
     */
    private Optional<TurnLease> findById(String leaseId) {
        String sql = "SELECT * FROM " + TABLE + " WHERE id = ? AND tenant_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, leaseId);
            statement.setString(2, tenantResolver.currentTenant());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询租约失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 结果行 → 租约事实。
     *
     * @param rows 结果行
     * @return 租约事实
     * @throws SQLException 读取失败
     */
    private static TurnLease read(ResultSet rows) throws SQLException {
        Timestamp releasedAt = rows.getTimestamp("released_at");
        return new TurnLease(
                rows.getString("id"),
                rows.getString("tenant_id"),
                rows.getString("session_id"),
                rows.getString("instruction_id"),
                rows.getString("owner"),
                TurnPriority.valueOf(rows.getString("priority")),
                rows.getTimestamp("acquired_at").toInstant(),
                rows.getTimestamp("expires_at").toInstant(),
                releasedAt == null ? null : releasedAt.toInstant());
    }
}
