package io.github.itaudio.agentplatform.adapter.execution.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryOutboxStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.execution.OutboxDispatcher;
import io.github.itaudio.agentplatform.spi.execution.OutboxEvent;
import io.github.itaudio.agentplatform.spi.execution.OutboxStatus;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 发件箱在真实 PostgreSQL 上的行为验证。
 *
 * <p><b>为什么内存实现不够</b>：
 * 发件箱的全部价值在于<b>事务原子性</b>与<b>部分索引</b>，
 * 这两件事只有真实数据库能验证。内存实现无法表达回滚。
 */
class PgOutboxStoreIntegrationTest {

    /** 容器镜像。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本（顺序执行）。 */
    private static final String[] MIGRATIONS = {
            "/db/migration/V4__agent_platform_execution_unit.sql",
            "/db/migration/V5__agent_platform_side_effect_safety.sql"
    };

    /** 租户。 */
    private static final String TENANT = "tenant-1";

    /** 容器。 */
    private static PostgreSQLContainer<?> postgres;

    /** 连接地址。 */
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
        for (String resource : MIGRATIONS) {
            applyMigration(resource);
        }
        databaseAvailable = true;
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("V5 收紧了发件箱状态约束并建立投递索引")
    void migrationTightensConstraints() {
        assumeDatabase();
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            // 状态只允许 PENDING / SENT：FAILED 不再是合法值。
            assertThatThrownBy(() -> statement.executeUpdate(
                    "INSERT INTO outbox_event (id, tenant_id, aggregate_type, aggregate_id,"
                            + " event_type, payload, status, attempt, created_at)"
                            + " VALUES ('e-bad', '" + TENANT + "', 'x', 'y', 'z', '{}'::jsonb,"
                            + " 'FAILED', 0, now())"))
                    .as("FAILED 不得再是合法状态")
                    .isInstanceOf(SQLException.class);

            // 已发送必须有发送时刻。
            assertThatThrownBy(() -> statement.executeUpdate(
                    "INSERT INTO outbox_event (id, tenant_id, aggregate_type, aggregate_id,"
                            + " event_type, payload, status, attempt, created_at, sent_at)"
                            + " VALUES ('e-sent', '" + TENANT + "', 'x', 'y', 'z', '{}'::jsonb,"
                            + " 'SENT', 1, now(), NULL)"))
                    .as("已发送必须有发送时刻")
                    .isInstanceOf(SQLException.class);

            for (String index : new String[] {"idx_outbox_dispatch", "idx_tool_call_unknown"}) {
                try (var rows = statement.executeQuery(
                        "SELECT COUNT(*) FROM pg_indexes WHERE indexname = '" + index + "'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getInt(1)).as("索引 %s 必须存在", index).isGreaterThan(0);
                }
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("校验 V5 迁移失败: " + exception.getMessage(), exception);
        }
    }

    @Test
    @DisplayName("业务回滚时事件不留下痕迹")
    void eventIsGoneWhenBusinessRollsBack() throws SQLException {
        assumeDatabase();
        PgOutboxStore store = newStore();
        String eventId = "evt-rollback";

        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            store.append(connection, event(eventId));
            // 模拟业务失败：整个事务回滚。
            connection.rollback();
        }

        assertThat(store.pending(10))
                .as("回滚后事件不得存在 —— 这正是发件箱要保证的原子性")
                .extracting(OutboxEvent::eventId)
                .doesNotContain(eventId);
    }

    @Test
    @DisplayName("业务提交则事件必在，投递后不再取出")
    void eventSurvivesCommitAndIsDispatchedOnce() throws SQLException {
        assumeDatabase();
        PgOutboxStore store = newStore();
        String eventId = "evt-commit";

        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            store.append(connection, event(eventId));
            connection.commit();
        }

        assertThat(store.pending(10)).extracting(OutboxEvent::eventId).contains(eventId);

        List<String> published = new ArrayList<>();
        OutboxDispatcher dispatcher = new OutboxDispatcher(store, Clock.system(ZoneOffset.UTC));
        OutboxDispatcher.DispatchReport report = dispatcher.dispatch(
                event -> published.add(event.eventId()), 10);

        assertThat(report.allSent()).isTrue();
        assertThat(published).containsExactly(eventId);
        assertThat(store.pending(10))
                .as("已发送不再被取出")
                .extracting(OutboxEvent::eventId)
                .doesNotContain(eventId);
    }

    @Test
    @DisplayName("投递失败不丢事件且尝试次数递增")
    void failedDispatchKeepsEventPending() throws SQLException {
        assumeDatabase();
        PgOutboxStore store = newStore();
        String eventId = "evt-fail";

        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            store.append(connection, event(eventId));
            connection.commit();
        }

        OutboxDispatcher dispatcher = new OutboxDispatcher(store, Clock.system(ZoneOffset.UTC));
        dispatcher.dispatch(event -> {
            throw new IllegalStateException("MQ 不可用");
        }, 10);

        OutboxEvent stillPending = store.pending(10).stream()
                .filter(event -> event.eventId().equals(eventId))
                .findFirst()
                .orElseThrow();
        assertThat(stillPending.status()).isEqualTo(OutboxStatus.PENDING);
        assertThat(stillPending.attempt()).isEqualTo(1);
    }

    @Test
    @DisplayName("跨租户不可见")
    void otherTenantIsInvisible() throws SQLException {
        assumeDatabase();
        PgOutboxStore mine = newStore();
        PgOutboxStore other = new PgOutboxStore(connectionProvider(), "tenant-2");
        String eventId = "evt-tenant";

        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            mine.append(connection, event(eventId));
            connection.commit();
        }

        assertThat(other.pending(10))
                .as("租户隔离必须由 SQL 条件保证")
                .extracting(OutboxEvent::eventId)
                .doesNotContain(eventId);
    }

    @Test
    @DisplayName("内存与数据库的语义一致（同一组断言）")
    void memoryAndDatabaseAgreeOnDispatchSemantics() throws SQLException {
        assumeDatabase();
        InMemoryOutboxStore memory = new InMemoryOutboxStore(TENANT);
        PgOutboxStore database = newStore();
        String eventId = "evt-parity";

        memory.append(event(eventId));
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            database.append(connection, event(eventId));
            connection.commit();
        }

        OutboxDispatcher memoryDispatcher =
                new OutboxDispatcher(memory, Clock.system(ZoneOffset.UTC));
        OutboxDispatcher databaseDispatcher =
                new OutboxDispatcher(database, Clock.system(ZoneOffset.UTC));

        // 容器内多个用例共享同一个库，待发送集合里可能有别的事件；
        // 因此断言「本事件」在两边都被投递且都不再取出，而不是比较总数。
        List<String> memoryPublished = new ArrayList<>();
        List<String> databasePublished = new ArrayList<>();
        memoryDispatcher.dispatch(event -> memoryPublished.add(event.eventId()), 100);
        databaseDispatcher.dispatch(event -> databasePublished.add(event.eventId()), 100);

        assertThat(memoryPublished).contains(eventId);
        assertThat(databasePublished).contains(eventId);
        assertThat(memory.pending(100)).extracting(OutboxEvent::eventId).doesNotContain(eventId);
        assertThat(database.pending(100)).extracting(OutboxEvent::eventId).doesNotContain(eventId);
    }

    // ---- 辅助 -----------------------------------------------------------------------

    /**
     * 前提：数据库可用。
     */
    private static void assumeDatabase() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
    }

    /**
     * 新建连接。
     *
     * @return 连接
     * @throws SQLException 连接失败
     */
    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * 连接工厂。
     *
     * @return 连接工厂
     */
    private static PgVectorLongTermStore.ConnectionProvider connectionProvider() {
        return () -> DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * 新发件箱（当前租户）。
     *
     * @return 发件箱
     */
    private static PgOutboxStore newStore() {
        return new PgOutboxStore(connectionProvider(), TENANT);
    }

    /**
     * 构造一条待发送事件。
     *
     * @param eventId 事件标识
     * @return 事件
     */
    private static OutboxEvent event(String eventId) {
        return new OutboxEvent(
                eventId, TENANT, "instruction", "ins-1", "instruction-completed", "{}",
                OutboxStatus.PENDING, 0, Instant.parse("2026-12-14T00:00:00Z"), null);
    }

    /**
     * 执行一个迁移脚本。
     *
     * @param resource 类路径资源
     * @throws IOException 读不到脚本
     */
    private static void applyMigration(String resource) throws IOException {
        String script;
        try (InputStream stream = PgOutboxStoreIntegrationTest.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IOException("迁移脚本不在类路径上: " + resource);
            }
            script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            for (String sql : MigrationScriptSplitter.split(script)) {
                statement.execute(sql);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "在真实 PostgreSQL 上执行迁移失败（" + resource + "）: "
                            + exception.getMessage(), exception);
        }
    }
}
