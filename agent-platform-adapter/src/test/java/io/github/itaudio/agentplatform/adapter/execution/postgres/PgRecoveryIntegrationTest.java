package io.github.itaudio.agentplatform.adapter.execution.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallScanner;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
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
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 恢复扫描在真实 PostgreSQL 上的端到端验证。
 *
 * <p><b>为什么必须打真实库</b>：
 * 超期扫描依赖 SQL 的期限比较与时区处理，
 * 内存实现用 {@code Instant} 直接比较，恰好绕过了这些最容易出错的地方。
 */
class PgRecoveryIntegrationTest {

    /** 容器镜像。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本。 */
    private static final String MIGRATION = "/db/migration/V4__agent_platform_execution_unit.sql";

    /** 租户。 */
    private static final String TENANT = "tenant-1";

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");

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
        applyMigration();
        databaseAvailable = true;
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("超期调用被正确分流，终态不被列出")
    void scansAndClassifiesStaleCalls() {
        assumeDatabase();
        PgExecutionStore store = newStore();

        store.createCall(call("rec-running", "scan-step-1", ToolCallStatus.RUNNING));
        store.createCall(call("rec-unknown", "scan-step-2", ToolCallStatus.UNKNOWN));
        store.createCall(call("rec-success", "scan-step-3", ToolCallStatus.SUCCESS));

        StaleCallScanner.ScanResult result = new StaleCallScanner(store).scan(NOW, 50);

        assertThat(result.of(StaleCallKind.RESUMABLE))
                .extracting(ToolCallRecord::recordId)
                .contains("rec-running");
        assertThat(result.of(StaleCallKind.NEEDS_PROBE))
                .as("未知态必须进入查证，而不是续跑")
                .extracting(ToolCallRecord::recordId)
                .contains("rec-unknown");
        assertThat(result.of(StaleCallKind.IGNORE))
                .as("已有结论的调用不该被恢复流程再碰")
                .extracting(ToolCallRecord::recordId)
                .doesNotContain("rec-success");
    }

    @Test
    @DisplayName("未超期的调用不进入扫描结果")
    void freshCallsAreNotStale() {
        assumeDatabase();
        PgExecutionStore store = newStore();
        store.createCall(new ToolCallRecord(
                "rec-fresh", TENANT, "session-1", "ins-1", "fresh-step-9", "tool-x", 1,
                "{}", null, ToolCallStatus.RUNNING,
                NOW.plusSeconds(3600), 0L, NOW, NOW));

        StaleCallScanner.ScanResult result = new StaleCallScanner(store).scan(NOW, 50);

        assertThat(result.of(StaleCallKind.RESUMABLE))
                .extracting(ToolCallRecord::recordId)
                .doesNotContain("rec-fresh");
    }

    @Test
    @DisplayName("内存与数据库实现的分流结果一致")
    void memoryAndDatabaseAgree() {
        assumeDatabase();
        InMemoryExecutionStore memory = new InMemoryExecutionStore(TENANT);
        PgExecutionStore database = newStore();

        for (ToolCallRecord record : List.of(
                call("rec-a", "parity-step-1", ToolCallStatus.RUNNING),
                call("rec-b", "parity-step-2", ToolCallStatus.TIMEOUT),
                call("rec-c", "parity-step-3", ToolCallStatus.CANCELLED))) {
            memory.createCall(record);
            database.createCall(record);
        }

        StaleCallScanner.ScanResult memoryResult =
                new StaleCallScanner(memory).scan(NOW, 50);
        StaleCallScanner.ScanResult databaseResult =
                new StaleCallScanner(database).scan(NOW, 50);

        for (StaleCallKind kind : StaleCallKind.values()) {
            assertThat(memoryResult.of(kind).stream().map(ToolCallRecord::recordId).sorted().toList())
                    .as("类别 %s 上内存与数据库必须一致", kind)
                    .isEqualTo(databaseResult.of(kind).stream()
                            .map(ToolCallRecord::recordId).sorted().toList());
        }
    }

    // ---- 辅助 -----------------------------------------------------------------------

    /**
     * 前提：数据库可用。
     */
    private static void assumeDatabase() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
    }

    /**
     * 新存储。
     *
     * @return 存储
     */
    private static PgExecutionStore newStore() {
        PgVectorLongTermStore.ConnectionProvider provider =
                () -> DriverManager.getConnection(jdbcUrl, username, password);
        TenantResolver resolver = () -> TENANT;
        return new PgExecutionStore(provider, resolver, Clock.system(ZoneOffset.UTC));
    }

    /**
     * 构造一条超期调用。
     *
     * @param recordId 流水标识
     * @param stepId   步骤标识
     * @param status   状态
     * @return 流水
     */
    private static ToolCallRecord call(String recordId, String stepId, ToolCallStatus status) {
        Instant past = NOW.minusSeconds(3600);
        return new ToolCallRecord(
                recordId, TENANT, "session-1", "ins-1", stepId, "tool-x", 1,
                "{}", status == ToolCallStatus.SUCCESS ? "{}" : null, status,
                past, 0L, past, past);
    }

    /**
     * 执行迁移。
     *
     * @throws IOException 脚本读不到
     */
    private static void applyMigration() throws IOException {
        String script;
        try (InputStream stream =
                     PgRecoveryIntegrationTest.class.getResourceAsStream(MIGRATION)) {
            if (stream == null) {
                throw new IOException("迁移脚本不在类路径上: " + MIGRATION);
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
                    "在真实 PostgreSQL 上执行迁移失败: " + exception.getMessage(), exception);
        }
    }
}
