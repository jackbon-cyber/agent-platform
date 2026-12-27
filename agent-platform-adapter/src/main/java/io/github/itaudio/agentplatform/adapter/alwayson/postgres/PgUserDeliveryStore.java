package io.github.itaudio.agentplatform.adapter.alwayson.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * `SendToUser` 单一出口的 PostgreSQL 实现。
 *
 * <p><b>序号由数据库序列分配</b>：并发投递严格递增；相同 `eventId` 经主键唯一约束
 * 返回既有记录，不消耗新序号。
 */
public final class PgUserDeliveryStore implements UserDeliveryStore {

    /** 表名。 */
    private static final String TABLE = "agent_user_delivery";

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
    public PgUserDeliveryStore(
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
    public UserDelivery append(
            String eventId, String tenantId, String sessionId,
            String payload, String toolCallId, java.time.Instant createdAt) {
        if (!tenantResolver.currentTenant().equals(tenantId)) {
            throw new IllegalArgumentException("投递租户与当前租户不一致: " + tenantId);
        }
        String sql = "INSERT INTO " + TABLE
                + " (event_id, tenant_id, session_id, payload, tool_call_id, created_at)"
                + " VALUES (?, ?, ?, ?::jsonb, ?, ?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, eventId);
            statement.setString(2, tenantId);
            statement.setString(3, sessionId);
            statement.setString(4, payload);
            statement.setString(5, toolCallId);
            statement.setTimestamp(6, Timestamp.from(createdAt));
            statement.executeUpdate();
            return findByEventId(tenantId, eventId).orElseThrow();
        } catch (SQLException exception) {
            if (PgUniqueViolation.isUniqueViolation(exception)) {
                return findByEventId(tenantId, eventId)
                        .orElseThrow(() -> new IllegalStateException(
                                "重放投递回读失败", exception));
            }
            throw new IllegalStateException("记录对外投递失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<UserDelivery> messages(
            String tenantId, String sessionId, long afterSequence, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("分页上限必须为正: " + limit);
        }
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tenant_id = ? AND session_id = ? AND sequence_no > ?"
                + " ORDER BY sequence_no LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantId);
            statement.setString(2, sessionId);
            statement.setLong(3, afterSequence);
            statement.setInt(4, limit);
            List<UserDelivery> result = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    result.add(read(rows));
                }
            }
            return List.copyOf(result);
        } catch (SQLException exception) {
            throw new IllegalStateException("查询对外投递失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<UserDelivery> findByEventId(String tenantId, String eventId) {
        String sql = "SELECT * FROM " + TABLE + " WHERE tenant_id = ? AND event_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantId);
            statement.setString(2, eventId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询对外投递失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 结果行 → 投递事实。
     *
     * @param rows 结果行
     * @return 投递事实
     * @throws SQLException 读取失败
     */
    private static UserDelivery read(ResultSet rows) throws SQLException {
        return new UserDelivery(
                rows.getString("event_id"),
                rows.getString("tenant_id"),
                rows.getString("session_id"),
                rows.getLong("sequence_no"),
                rows.getString("payload"),
                rows.getString("tool_call_id"),
                rows.getTimestamp("created_at").toInstant());
    }
}
