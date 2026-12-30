package io.github.itaudio.agentplatform.adapter.execution.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.ExecutionUnitContract;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * PostgreSQL 执行单元对共享契约的验证。
 *
 * <p><b>为什么必须打真实数据库</b>：
 * 内存实现与真实库的差异恰恰藏在最贵的地方 ——
 * 唯一约束、条件更新的影响行数、JSONB 的读写、时间戳时区。
 * 只在内存实现上验证，等于默认「数据库也差不多」。
 *
 * <p><b>迁移脚本必须读真实文件</b>：手抄一份 DDL 会与脚本各自漂移，
 * 测试就在验证一张生产环境不存在的表。
 *
 * <p><b>Docker 不可用时逐条跳过</b>并留下跳过计数，
 * 而不是让整个类从报告里消失 —— 读者要能区分「被跳过」与「根本没写」。
 */
class PgExecutionUnitContractTest extends ExecutionUnitContract {

    /** 容器镜像 —— 与其它 PostgreSQL 集成测试一致。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本在类路径上的位置。 */
    private static final String MIGRATION_RESOURCE =
            "/db/migration/V4__agent_platform_execution_unit.sql";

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
        // 迁移失败必须让测试失败，而不是静默跳过 ——
        // 否则「脚本在真实库上跑不通」会被伪装成「环境不可用」。
        applyMigration();
        databaseAvailable = true;
    }

    @Override
    protected String currentTenant() {
        return "tenant-1";
    }

    @Override
    protected ExecutionUnitPort newPort() {
        assumeTrue(databaseAvailable, "真实 PostgreSQL 不可用 —— 跳过本条测试");
        TenantResolver resolver = () -> currentTenant();
        PgVectorLongTermStore.ConnectionProvider provider =
                () -> DriverManager.getConnection(jdbcUrl, username, password);
        PgExecutionStore store = new PgExecutionStore(
                provider, resolver, Clock.system(ZoneOffset.UTC));
        return new PostgresExecutionUnitAdapter(store);
    }

    /**
     * 执行真实的迁移脚本。
     *
     * @throws IOException 脚本读不到时抛出
     */
    private static void applyMigration() throws IOException {
        String script;
        try (InputStream stream = PgExecutionUnitContractTest.class
                .getResourceAsStream(MIGRATION_RESOURCE)) {
            if (stream == null) {
                throw new IOException("迁移脚本不在类路径上: " + MIGRATION_RESOURCE);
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
                    "在真实 PostgreSQL 上执行迁移脚本失败: " + exception.getMessage(), exception);
        }
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("迁移 执行单元的全部表与防重唯一约束已建立")
    void migrationCreatesTablesAndIdempotencyConstraint() {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement()) {
            for (String table : new String[] {
                    "agent_session", "agent_instruction", "agent_message",
                    "tool_call_record", "agent_state", "outbox_event", "agent_hitl_approval" }) {
                try (var resultSet = statement.executeQuery(
                        "SELECT to_regclass('public." + table + "') IS NOT NULL")) {
                    assertThat(resultSet.next()).isTrue();
                    assertThat(resultSet.getBoolean(1))
                            .as("表 %s 必须由迁移脚本建立", table)
                            .isTrue();
                }
            }
            // 防重核心：唯一约束必须真的在库上。
            try (var resultSet = statement.executeQuery(
                    "SELECT COUNT(*) FROM pg_indexes WHERE tablename = 'tool_call_record'"
                            + " AND indexname LIKE '%idempotency%'")) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getInt(1))
                        .as("幂等键必须有唯一索引，否则重试照样产生重复副作用")
                        .isGreaterThan(0);
            }
            // 恢复守护的扫描索引。
            try (var resultSet = statement.executeQuery(
                    "SELECT COUNT(*) FROM pg_indexes WHERE tablename = 'tool_call_record'"
                            + " AND indexname = 'idx_tool_call_stale'")) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getInt(1)).isGreaterThan(0);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("校验迁移结果失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 契约断言真的在真实数据库上跑过后，登记「该实现已验证」。
     *
     * <p><b>为什么登记必须在断言之后</b>：登记是给生产门禁看的凭据，
     * 声称的是「这个实现跑过了契约」。
     * 环境不可用时若也登记，那份凭据就是谎言 ——
     * 门禁会放行一个从没跑过契约的实现。
     * 因此这里以 {@link #databaseAvailable} 为前提：环境不可用就<b>不</b>登记。
     */
    @org.junit.jupiter.api.AfterAll
    static void registerVerifiedImplementation() {
        if (databaseAvailable) {
            io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry
                    .markVerified(ExecutionUnitPort.PORT_ID, PostgresExecutionUnitAdapter
                            .IMPLEMENTATION_ID);
        }
        if (postgres != null) {
            postgres.stop();
        }
    }
}
