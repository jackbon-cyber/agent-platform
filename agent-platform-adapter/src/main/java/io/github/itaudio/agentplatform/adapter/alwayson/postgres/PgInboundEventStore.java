package io.github.itaudio.agentplatform.adapter.alwayson.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventRegistration;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

/**
 * 渠道事件的 PostgreSQL 去重存储。
 *
 * <p><b>不用先查后插</b>：唯一约束 {@code uk_inbound_event_identity} 在并发下原子判定，
 * 捕获唯一冲突后回读既有事件，与内存实现语义一致。
 */
public final class PgInboundEventStore implements InboundEventStore {

    /** 表名。 */
    private static final String TABLE = "agent_inbound_event";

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
    public PgInboundEventStore(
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
    public InboundEventRegistration register(InboundEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("渠道事件不能为空");
        }
        if (!tenantResolver.currentTenant().equals(event.tenantId())) {
            throw new IllegalArgumentException("事件租户与当前租户不一致: " + event.tenantId());
        }
        String sql = "INSERT INTO " + TABLE
                + " (id, tenant_id, channel_type, external_event_id, session_id,"
                + " trust_level, payload, received_at) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, event.eventId());
            statement.setString(2, event.tenantId());
            statement.setString(3, event.channelType());
            statement.setString(4, event.externalEventId());
            statement.setString(5, event.sessionId());
            statement.setString(6, event.trustLevel().name());
            statement.setString(7, event.payload());
            statement.setTimestamp(8, Timestamp.from(event.receivedAt()));
            statement.executeUpdate();
            return new InboundEventRegistration(event, false);
        } catch (SQLException exception) {
            if (PgUniqueViolation.isUniqueViolation(exception)) {
                Optional<InboundEvent> existing = findByIdentity(
                        event.tenantId(), event.channelType(), event.externalEventId());
                return existing.map(found -> new InboundEventRegistration(found, true))
                        .orElseThrow(() -> new IllegalStateException(
                                "去重冲突但回读既有事件失败", exception));
            }
            throw new IllegalStateException("登记渠道事件失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 按去重身份回读既有事件。
     *
     * @param tenantId        租户标识
     * @param channelType     渠道类型
     * @param externalEventId 外部事件标识
     * @return 既有事件；不存在时为空
     */
    private Optional<InboundEvent> findByIdentity(
            String tenantId, String channelType, String externalEventId) {
        String sql = "SELECT * FROM " + TABLE
                + " WHERE tenant_id = ? AND channel_type = ? AND external_event_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantId);
            statement.setString(2, channelType);
            statement.setString(3, externalEventId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(read(rows)) : Optional.empty();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("回读渠道事件失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 结果行 → 事件事实。
     *
     * @param rows 结果行
     * @return 事件事实
     * @throws SQLException 读取失败
     */
    private static InboundEvent read(ResultSet rows) throws SQLException {
        Instant receivedAt = rows.getTimestamp("received_at").toInstant();
        return new InboundEvent(
                rows.getString("id"),
                rows.getString("tenant_id"),
                rows.getString("channel_type"),
                rows.getString("external_event_id"),
                rows.getString("session_id"),
                InboundEventSourceTrust.valueOf(rows.getString("trust_level")),
                rows.getString("payload"),
                receivedAt);
    }
}
