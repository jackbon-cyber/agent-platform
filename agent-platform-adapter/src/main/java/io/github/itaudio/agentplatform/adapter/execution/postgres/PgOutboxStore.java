package io.github.itaudio.agentplatform.adapter.execution.postgres;

import io.github.itaudio.agentplatform.spi.execution.OutboxEvent;
import io.github.itaudio.agentplatform.spi.execution.OutboxStatus;
import io.github.itaudio.agentplatform.spi.execution.store.OutboxStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;

/**
 * PostgreSQL 发件箱实现。
 *
 * <p><b>它默认参与调用方的事务</b>（{@link #append} 使用传入的连接）：
 * 这是「业务提交则事件必在」的唯一保证。
 * 若自己开新事务，就重新出现了双写窗口 —— 业务回滚而事件已发出。
 *
 * <p><b>取件走部分索引</b>：{@code WHERE status = 'PENDING'} 的索引
 * 让扫描量与积压量成正比，而不是与历史总量成正比。
 *
 * <p><b>租户过滤</b>：所有语句都带租户条件，防止跨租户读写。
 */
public final class PgOutboxStore implements OutboxStore {

    /** 数据源。 */
    private final PgVectorLongTermStore.ConnectionProvider connectionProvider;

    /** 租户标识。 */
    private final String tenantId;

    /**
     * 构造发件箱。
     *
     * @param connectionProvider 连接工厂
     * @param tenantId   租户标识
     */
    public PgOutboxStore(PgVectorLongTermStore.ConnectionProvider connectionProvider, String tenantId) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.tenantId = tenantId;
    }

    /**
     * 在<b>调用方的事务</b>里追加事件。
     *
     * @param connection 调用方的连接（不在此关闭）
     * @param event      事件
     * @return 追加后的事件
     * @throws SQLException 数据库错误
     */
    public OutboxEvent append(Connection connection, OutboxEvent event) throws SQLException {
        if (!tenantId.equals(event.tenantId())) {
            throw new IllegalArgumentException("事件租户与发件箱租户不一致: " + event.tenantId());
        }
        String sql = """
                INSERT INTO outbox_event
                    (id, tenant_id, aggregate_type, aggregate_id, event_type, payload,
                     status, attempt, created_at, sent_at)
                VALUES (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, event.eventId());
            statement.setString(2, event.tenantId());
            statement.setString(3, event.aggregateType());
            statement.setString(4, event.aggregateId());
            statement.setString(5, event.eventType());
            // 显式 jsonb 转换：列是 jsonb，未转型的字符串参数会被 PostgreSQL 拒绝。
            statement.setString(6, event.payload());
            statement.setString(7, event.status().name());
            statement.setInt(8, event.attempt());
            statement.setTimestamp(9, Timestamp.from(event.createdAt()));
            statement.setTimestamp(10, event.sentAt() == null ? null : Timestamp.from(event.sentAt()));
            statement.executeUpdate();
        }
        return event;
    }

    @Override
    public OutboxEvent append(OutboxEvent event) {
        try (Connection connection = connectionProvider.connection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                OutboxEvent appended = append(connection, event);
                connection.commit();
                return appended;
            } catch (SQLException | RuntimeException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("写入发件箱失败: " + event.eventId(), failure);
        }
    }

    @Override
    public List<OutboxEvent> pending(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        String sql = """
                SELECT id, tenant_id, aggregate_type, aggregate_id, event_type, payload,
                       status, attempt, created_at, sent_at
                  FROM outbox_event
                 WHERE tenant_id = ? AND status = 'PENDING'
                 ORDER BY created_at
                 LIMIT ?
                """;
        try (Connection connection = connectionProvider.connection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantId);
            statement.setInt(2, limit);
            List<OutboxEvent> pending = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    pending.add(map(rows));
                }
            }
            return List.copyOf(pending);
        } catch (SQLException failure) {
            throw new IllegalStateException("读取发件箱失败", failure);
        }
    }

    @Override
    public OutboxEvent markSent(String eventId, Instant sentAt) {
        String sql = """
                UPDATE outbox_event
                   SET status = 'SENT', attempt = attempt + 1, sent_at = ?
                 WHERE id = ? AND tenant_id = ? AND status = 'PENDING'
                """;
        return updateOne(sql, eventId, statement -> {
            statement.setTimestamp(1, Timestamp.from(sentAt));
            statement.setString(2, eventId);
            statement.setString(3, tenantId);
        });
    }

    @Override
    public OutboxEvent markFailedAttempt(String eventId) {
        // 失败不改变状态：仍是 PENDING，只是尝试次数增加。
        String sql = """
                UPDATE outbox_event
                   SET attempt = attempt + 1
                 WHERE id = ? AND tenant_id = ? AND status = 'PENDING'
                """;
        return updateOne(sql, eventId, statement -> {
            statement.setString(1, eventId);
            statement.setString(2, tenantId);
        });
    }

    /**
     * 执行一条单行更新并回读结果。
     *
     * @param sql      更新语句
     * @param eventId  事件标识
     * @param binder   参数绑定
     * @return 更新后的事件
     */
    private OutboxEvent updateOne(
            String sql, String eventId, SqlBinder binder) {
        try (Connection connection = connectionProvider.connection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            int updated = statement.executeUpdate();
            if (updated != 1) {
                throw new IllegalStateException("事件不存在或已发送: " + eventId);
            }
            return find(connection, eventId);
        } catch (SQLException failure) {
            throw new IllegalStateException("更新发件箱失败: " + eventId, failure);
        }
    }

    /**
     * 读取单条事件。
     *
     * @param connection 连接
     * @param eventId    事件标识
     * @return 事件
     * @throws SQLException 数据库错误
     */
    private OutboxEvent find(Connection connection, String eventId) throws SQLException {
        String sql = """
                SELECT id, tenant_id, aggregate_type, aggregate_id, event_type, payload,
                       status, attempt, created_at, sent_at
                  FROM outbox_event
                 WHERE id = ? AND tenant_id = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, eventId);
            statement.setString(2, tenantId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new IllegalStateException("事件不存在: " + eventId);
                }
                return map(rows);
            }
        }
    }

    /**
     * 行 → 事件。
     *
     * @param rows 结果行
     * @return 事件
     * @throws SQLException 读取错误
     */
    private static OutboxEvent map(ResultSet rows) throws SQLException {
        Timestamp sentAt = rows.getTimestamp("sent_at");
        return new OutboxEvent(
                rows.getString("id"),
                rows.getString("tenant_id"),
                rows.getString("aggregate_type"),
                rows.getString("aggregate_id"),
                rows.getString("event_type"),
                rows.getString("payload"),
                OutboxStatus.valueOf(rows.getString("status")),
                rows.getInt("attempt"),
                rows.getTimestamp("created_at").toInstant(),
                sentAt == null ? null : sentAt.toInstant());
    }

    /**
     * 参数绑定。
     */
    @FunctionalInterface
    private interface SqlBinder {
        /**
         * 绑定参数。
         *
         * @param statement 语句
         * @throws SQLException 绑定错误
         */
        void bind(PreparedStatement statement) throws SQLException;
    }
}
