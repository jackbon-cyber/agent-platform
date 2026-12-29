// d:\myproject\agent-platform\agent-platform-adapter\src\main\java\io\github\itaudio\agentplatform\adapter\governance\jdbc\JdbcCredentialStore.java
package io.github.itaudio.agentplatform.adapter.governance.jdbc;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore.ConnectionProvider;
import io.github.itaudio.agentplatform.spi.governance.Credential;
import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.CredentialStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * JDBC 凭据存储 —— 只落密文，明文只经 {@link #decrypt} 一次性返回。
 *
 * <p>租户由 {@link TenantResolver} 强制注入；表含密文三元组
 * （ciphertext / iv / key_id），密钥轮换后旧密文仍带旧 key_id 不会被误解。
 */
public final class JdbcCredentialStore implements CredentialStore {

    /** 表名。 */
    public static final String TABLE = "agent_credential";

    /** 连接工厂。 */
    private final ConnectionProvider connectionProvider;

    /** 租户解析器。 */
    private final TenantResolver tenantResolver;

    /** 加解密器。 */
    private final CredentialCipher cipher;

    /** 表结构是否已初始化。 */
    private volatile boolean schemaReady;

    /**
     * 构造存储。
     *
     * @param connectionProvider 连接工厂
     * @param tenantResolver     租户解析器
     * @param cipher             加解密器
     */
    public JdbcCredentialStore(ConnectionProvider connectionProvider,
            TenantResolver tenantResolver, CredentialCipher cipher) {
        if (connectionProvider == null || tenantResolver == null || cipher == null) {
            throw new IllegalArgumentException("连接工厂、租户解析器与加解密器不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.tenantResolver = tenantResolver;
        this.cipher = cipher;
    }

    /** 确保凭据表存在（幂等 DDL）。 */
    private void ensureSchema() {
        if (schemaReady) {
            return;
        }
        synchronized (this) {
            if (schemaReady) {
                return;
            }
            try (Connection connection = connectionProvider.connection();
                    Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                        + "tenant_id VARCHAR(128) NOT NULL,"
                        + "name VARCHAR(256) NOT NULL,"
                        + "type VARCHAR(128) NOT NULL,"
                        + "ciphertext CLOB NOT NULL,"
                        + "iv VARCHAR(128) NOT NULL,"
                        + "key_id VARCHAR(128) NOT NULL,"
                        + "version BIGINT NOT NULL,"
                        + "rotated_at TIMESTAMP NOT NULL,"
                        + "created_at TIMESTAMP NOT NULL,"
                        + "PRIMARY KEY (tenant_id, name))");
                schemaReady = true;
            } catch (SQLException exception) {
                throw new IllegalStateException("初始化凭据表失败", exception);
            }
        }
    }

    @Override
    public Optional<Credential> save(Credential credential) {
        if (credential == null) {
            throw new IllegalArgumentException("凭据不能为空");
        }
        ensureSchema();
        String tenantId = tenantResolver.currentTenant();
        Optional<Credential> previous = find(credential.name());
        Credential scoped = new Credential(tenantId, credential.name(), credential.type(),
                credential.ciphertext(), credential.iv(), credential.keyId(), credential.version(),
                credential.rotatedAt(), credential.createdAt());
        // 先更新后插入（标准 SQL）：不依赖 H2/PG 各自的 MERGE/ON CONFLICT 方言。
        String updateSql = "UPDATE " + TABLE + " SET type = ?, ciphertext = ?, iv = ?, key_id = ?,"
                + " version = ?, rotated_at = ?, created_at = ? WHERE tenant_id = ? AND name = ?";
        String insertSql = "INSERT INTO " + TABLE
                + " (tenant_id, name, type, ciphertext, iv, key_id, version, rotated_at, created_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection connection = connectionProvider.connection()) {
            int updated;
            try (PreparedStatement statement = connection.prepareStatement(updateSql)) {
                statement.setString(1, scoped.type());
                statement.setString(2, scoped.ciphertext());
                statement.setString(3, scoped.iv());
                statement.setString(4, scoped.keyId());
                statement.setLong(5, scoped.version());
                statement.setTimestamp(6, Timestamp.from(scoped.rotatedAt()));
                statement.setTimestamp(7, Timestamp.from(scoped.createdAt()));
                statement.setString(8, scoped.tenantId());
                statement.setString(9, scoped.name());
                updated = statement.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement statement = connection.prepareStatement(insertSql)) {
                    statement.setString(1, scoped.tenantId());
                    statement.setString(2, scoped.name());
                    statement.setString(3, scoped.type());
                    statement.setString(4, scoped.ciphertext());
                    statement.setString(5, scoped.iv());
                    statement.setString(6, scoped.keyId());
                    statement.setLong(7, scoped.version());
                    statement.setTimestamp(8, Timestamp.from(scoped.rotatedAt()));
                    statement.setTimestamp(9, Timestamp.from(scoped.createdAt()));
                    statement.executeUpdate();
                }
            }
            return previous;
        } catch (SQLException exception) {
            throw new IllegalStateException("保存凭据失败: " + scoped.name(), exception);
        }
    }

    @Override
    public Optional<Credential> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        ensureSchema();
        String sql = "SELECT tenant_id, name, type, ciphertext, iv, key_id, version, rotated_at, created_at FROM "
                + TABLE + " WHERE tenant_id = ? AND name = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, name);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Credential(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7),
                        rs.getTimestamp(8).toInstant(), rs.getTimestamp(9).toInstant()));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询凭据失败: " + name, exception);
        }
    }

    @Override
    public Optional<CredentialMetadata> findMetadata(String name) {
        return find(name).map(Credential::metadata);
    }

    @Override
    public List<CredentialMetadata> listMetadata() {
        ensureSchema();
        String sql = "SELECT tenant_id, name, type, version, rotated_at, created_at FROM " + TABLE
                + " WHERE tenant_id = ? ORDER BY name";
        List<CredentialMetadata> result = new ArrayList<>();
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    result.add(new CredentialMetadata(rs.getString(1), rs.getString(2), rs.getString(3),
                            rs.getLong(4), rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()));
                }
            }
            return List.copyOf(result);
        } catch (SQLException exception) {
            throw new IllegalStateException("列出凭据元信息失败", exception);
        }
    }

    @Override
    public Optional<String> decrypt(String name) {
        Optional<Credential> credential = find(name);
        if (credential.isEmpty()) {
            return Optional.empty();
        }
        Credential value = credential.get();
        return Optional.of(cipher.decrypt(new CredentialCipher.EncryptedSecret(
                value.ciphertext(), value.iv(), value.keyId())));
    }
}
