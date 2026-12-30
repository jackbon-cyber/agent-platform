package io.github.itaudio.agentplatform.adapter.execution.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalGate;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalDecisionConflictException;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 审批存储在真实 PostgreSQL 上的端到端验证。
 *
 * <p><b>为什么必须打真实库</b>：
 * 「同一次调用只能有一张待审批单」与「并发决定不得覆盖」都是<b>数据库行为</b>
 * （部分唯一索引、条件更新）。内存实现只能验证我们自己写的逻辑。
 */
class PgApprovalStoreIntegrationTest {

    /** 容器镜像。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本（顺序执行）。 */
    private static final String[] MIGRATIONS = {
            "/db/migration/V4__agent_platform_execution_unit.sql",
            "/db/migration/V6__agent_platform_hitl_guardrails.sql"
    };

    /** 租户。 */
    private static final String TENANT = "tenant-1";

    /** 申请时刻。 */
    private static final Instant T0 = Instant.parse("2026-12-14T00:00:00Z");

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
        for (String migration : MIGRATIONS) {
            applyMigration(migration);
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
    @DisplayName("同一调用不能有两张待审批单")
    void onlyOnePendingApprovalPerCall() {
        assumeDatabase();
        ApprovalStore store = newStore();

        store.create(approval("ap-1", "rec-dup"));
        assertThatThrownBy(() -> store.create(approval("ap-2", "rec-dup")))
                .as("部分唯一索引必须挡住第二张待审批单")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("决定后可以再申请新的审批单")
    void newApprovalAfterDecision() {
        assumeDatabase();
        ApprovalStore store = newStore();

        ApprovalRequest first = store.create(approval("ap-3", "rec-reapply"));
        store.saveDecision(first.reject("ops-admin", "工单信息不完整", T0.plusSeconds(30)));

        // 已决定的那张不再占用唯一约束：重新申请是允许的。
        ApprovalRequest second = store.create(approval("ap-4", "rec-reapply"));
        assertThat(second.status()).isEqualTo(ApprovalStatus.PENDING);
    }

    @Test
    @DisplayName("并发决定只有一个生效，另一个报冲突")
    void concurrentDecisionConflicts() {
        assumeDatabase();
        ApprovalStore store = newStore();
        store.create(approval("ap-5", "rec-conflict"));

        ApprovalRequest loaded = store.find("ap-5").orElseThrow();
        store.saveDecision(loaded.approve("ops-admin", "同意", T0.plusSeconds(10)));

        assertThatThrownBy(() -> store.saveDecision(
                loaded.reject("other-admin", "反悔", T0.plusSeconds(20))))
                .as("条件更新影响行数为零时必须报冲突，不得覆盖")
                .isInstanceOf(ApprovalDecisionConflictException.class);
    }

    @Test
    @DisplayName("过期批准不放行，且记录保持原样")
    void expiredApprovalDeniesButRecordRemains() {
        assumeDatabase();
        ApprovalStore store = newStore();
        ApprovalRequest created = store.create(approval("ap-6", "rec-expire"));
        store.saveDecision(created.approve("ops-admin", "同意", T0.plusSeconds(10)));

        ApprovalRequest loaded = store.find("ap-6").orElseThrow();

        assertThat(ApprovalGate.allows(loaded, T0.plusSeconds(60))).isTrue();
        assertThat(ApprovalGate.allows(loaded, T0.plusSeconds(7200)))
                .as("过期后必须重新申请")
                .isFalse();
        assertThat(loaded.status())
                .as("过期不写回状态：审计仍要看到它曾获批")
                .isEqualTo(ApprovalStatus.APPROVED);
    }

    @Test
    @DisplayName("待审批列表排除已过期项")
    void pendingListExcludesExpired() {
        assumeDatabase();
        ApprovalStore store = newStore();
        store.create(approval("ap-7", "rec-pending"));

        assertThat(store.listPending(T0.plusSeconds(60), 50))
                .extracting(ApprovalRequest::approvalId)
                .contains("ap-7");
        assertThat(store.listPending(T0.plusSeconds(7200), 50))
                .as("过期的不再列出：它已无法被批准成有效批准")
                .extracting(ApprovalRequest::approvalId)
                .doesNotContain("ap-7");
    }

    @Test
    @DisplayName("跨租户不可见")
    void otherTenantIsInvisible() {
        assumeDatabase();
        ApprovalStore mine = newStore();
        mine.create(approval("ap-8", "rec-tenant"));

        PgApprovalStore other = new PgApprovalStore(connectionProvider(), () -> "tenant-2");

        assertThat(other.find("ap-8")).as("租户隔离必须由 SQL 条件保证").isEmpty();
    }

    @Test
    @DisplayName("内存与数据库对同一组操作给出一致结论")
    void memoryAndDatabaseAgree() {
        assumeDatabase();
        ApprovalStore memory = new InMemoryApprovalStore(TENANT);
        ApprovalStore database = newStore();

        for (ApprovalStore store : new ApprovalStore[] {memory, database}) {
            ApprovalRequest created = store.create(approval("ap-parity", "rec-parity"));
            store.saveDecision(created.approve("ops-admin", "同意", T0.plusSeconds(10)));
            ApprovalRequest loaded = store.find("ap-parity").orElseThrow();
            assertThat(ApprovalGate.allows(loaded, T0.plusSeconds(60))).isTrue();
            assertThat(ApprovalGate.allows(loaded, T0.plusSeconds(7200))).isFalse();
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
     * 连接工厂。
     *
     * @return 连接工厂
     */
    private static PgVectorLongTermStore.ConnectionProvider connectionProvider() {
        return () -> DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * 新存储。
     *
     * @return 存储
     */
    private static ApprovalStore newStore() {
        return new PgApprovalStore(connectionProvider(), () -> TENANT);
    }

    /**
     * 构造审批单（期限 1 小时）。
     *
     * @param approvalId 审批单标识
     * @param toolCallId 调用流水标识
     * @return 审批单
     */
    private static ApprovalRequest approval(String approvalId, String toolCallId) {
        return new ApprovalRequest(
                approvalId, TENANT, "session-1", "ins-1", toolCallId, "tool-email",
                ToolRiskLevel.REQUIRES_APPROVAL, "agent-x", T0, T0.plusSeconds(3600),
                ApprovalStatus.PENDING, null, null, null);
    }

    /**
     * 执行一个迁移脚本。
     *
     * @param resource 类路径资源
     * @throws IOException 读不到脚本
     */
    private static void applyMigration(String resource) throws IOException {
        String script;
        try (InputStream stream =
                     PgApprovalStoreIntegrationTest.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IOException("迁移脚本不在类路径上: " + resource);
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
                    "在真实 PostgreSQL 上执行迁移失败（" + resource + "）: "
                            + exception.getMessage(), exception);
        }
    }
}
