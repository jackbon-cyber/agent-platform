package io.github.itaudio.agentplatform.adapter.alwayson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.postgres.PgUserDeliveryStore;
import io.github.itaudio.agentplatform.adapter.execution.postgres.MigrationScriptSplitter;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 常驻 Agent P0 存储在真实 PostgreSQL 上的共享契约验证。
 *
 * <p>迁移脚本读真实文件并执行；Docker 不可用时逐条跳过并留下跳过计数。
 */
class PgAlwaysOnStoreContractTest extends AlwaysOnStoreContract {

    /** 容器镜像。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本（按顺序）；V7 扩展 V4/V6 建立的审批状态约束。 */
    private static final String[] MIGRATIONS = {
            "/db/migration/V4__agent_platform_execution_unit.sql",
            "/db/migration/V5__agent_platform_side_effect_safety.sql",
            "/db/migration/V6__agent_platform_hitl_guardrails.sql",
            "/db/migration/V7__agent_platform_always_on_p0.sql"
    };

    /** 当前租户（线程隔离，测试跨租户场景时切换）。 */
    private static final ThreadLocal<String> CURRENT_TENANT =
            ThreadLocal.withInitial(() -> TENANT);

    /** 容器。 */
    private static PostgreSQLContainer<?> postgres;

    /** JDBC URL。 */
    private static String jdbcUrl;

    /** 用户名。 */
    private static String username;

    /** 密码。 */
    private static String password;

    /** 数据库是否可用。 */
    private static boolean databaseAvailable;

    @BeforeAll
    static void startDatabase() throws IOException {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker 环境不可用 —— 跳过真实 PostgreSQL 验证");
        postgres = new PostgreSQLContainer<>(IMAGE)
                    .withStartupTimeout(java.time.Duration.ofMinutes(3))
                    .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"));
        postgres.start();
        jdbcUrl = postgres.getJdbcUrl();
        username = postgres.getUsername();
        password = postgres.getPassword();
        applyMigration();
        databaseAvailable = true;
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Override
    protected void switchTenant(String tenantId) {
        CURRENT_TENANT.set(tenantId);
    }

    @Override
    protected InboundEventStore newEventStore() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
        return new PgInboundEventStore(provider(), resolver());
    }
    @Override
    protected TurnLeaseStore newLeaseStore() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
        return new PgTurnLeaseStore(provider(), resolver());
    }

    @Override
    protected UserDeliveryStore newDeliveryStore() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
        return new PgUserDeliveryStore(provider(), resolver());
    }

    @Test
    @DisplayName("迁移 V7 建立了三张新表")
    void migrationCreatesTables() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute("SELECT count(*) FROM agent_inbound_event");
            statement.execute("SELECT count(*) FROM agent_turn_lease");
            statement.execute("SELECT count(*) FROM agent_user_delivery");
            assertThat(statement.execute(
                    "SELECT 1 FROM information_schema.tables"
                            + " WHERE table_name IN ('agent_inbound_event',"
                            + " 'agent_turn_lease', 'agent_user_delivery')")).isTrue();
        } catch (SQLException exception) {
            throw new IllegalStateException("校验迁移表失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 构造连接工厂。
     *
     * @return 连接工厂
     */
    private static PgVectorLongTermStore.ConnectionProvider provider() {
        return () -> DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * 构造租户解析。
     *
     * @return 租户解析
     */
    private static TenantResolver resolver() {
        return () -> CURRENT_TENANT.get();
    }

    /**
     * 按顺序执行真实迁移脚本。
     *
     * @throws IOException 脚本不可读时抛出
     */
    private static void applyMigration() throws IOException {
        for (String migration : MIGRATIONS) {
            String script;
            try (InputStream stream = PgAlwaysOnStoreContractTest.class.getResourceAsStream(migration)) {
                if (stream == null) {
                    throw new IOException("迁移脚本不在类路径上: " + migration);
                }
                script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                    Statement statement = connection.createStatement()) {
                for (String sql : MigrationScriptSplitter.split(script)) {
                    statement.execute(sql);
                }
            } catch (SQLException exception) {
                throw new IllegalStateException(
                        "执行迁移失败 " + migration + ": " + exception.getMessage(), exception);
            }
        }
    }
}
