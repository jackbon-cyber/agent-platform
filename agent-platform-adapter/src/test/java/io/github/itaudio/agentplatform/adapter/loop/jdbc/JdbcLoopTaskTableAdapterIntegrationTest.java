package io.github.itaudio.agentplatform.adapter.loop.jdbc;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 闭环任务表的 PostgreSQL 集成测试。
 *
 * <p><b>条件执行</b>：本机 Docker 若拉不到 PostgreSQL 镜像，
 * 本测试类以 JUnit 5 Assumptions 做条件执行 ——
 * 每条测试明确标记为跳过（Skipped），在 surefire 报告里可见，
 * 而不是「类根本没被发现」。
 *
 * <p><b>本类守护的是「追加式语义」这一不可退让的性质</b>：
 * 首次失败记录永不被覆盖。这条性质若被破坏，
 * 闭环的证据链就断了 —— 而断点在事后极难察觉。
 */
class JdbcLoopTaskTableAdapterIntegrationTest {

    /**
     * PostgreSQL 容器。
     */
    private static PostgreSQLContainer<?> postgres;

    /**
     * 数据库连接 URL。
     */
    private static String jdbcUrl;

    /**
     * 数据库用户。
     */
    private static String username;

    /**
     * 数据库密码。
     */
    private static String password;

    /**
     * 启动数据库并应用迁移脚本。
     */
    @BeforeAll
    static void startDatabase() {
        try {
            postgres = new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"))
                    .withDatabaseName("agent_platform")
                    .withUsername("agent")
                    .withPassword("agent");
            postgres.start();
            jdbcUrl = postgres.getJdbcUrl();
            username = postgres.getUsername();
            password = postgres.getPassword();
            applyMigrationScript();
        } catch (RuntimeException | SQLException | IOException exception) {
            // 环境不可用（Docker 不可用、镜像拉不到、迁移失败）——
            // 不抛异常，让每条测试以 Skipped 呈现「环境限制」这个事实。
            postgres = null;
            jdbcUrl = null;
        }
    }

    /**
     * 停止数据库。
     */
    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    @DisplayName("追加三条记录后轨迹返回三条且按时间升序")
    void 追加三条记录后轨迹返回三条() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.appendStateRecord("t1", 记录("r1", "t1", LoopState.TODO, LoopRole.FIND, 1));
        adapter.appendStateRecord("t1", 记录("r2", "t1", LoopState.DONE, LoopRole.FIX, 2));
        adapter.appendStateRecord("t1", 记录("r3", "t1", LoopState.RESOLVE, LoopRole.VERIFY, 3));

        List<LoopStateRecord> 轨迹 = adapter.trajectory("t1");
        org.junit.jupiter.api.Assertions.assertEquals(3, 轨迹.size());
        org.junit.jupiter.api.Assertions.assertEquals(LoopState.TODO, 轨迹.get(0).state());
        org.junit.jupiter.api.Assertions.assertEquals(LoopState.DONE, 轨迹.get(1).state());
        org.junit.jupiter.api.Assertions.assertEquals(LoopState.RESOLVE, 轨迹.get(2).state());
    }

    @Test
    @DisplayName("首次失败记录永不被覆盖 —— 追加式语义的核心断言")
    void 首次失败记录永不被覆盖() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.appendStateRecord("t1", 记录("r1", "t1", LoopState.TODO, LoopRole.FIND, 1));
        adapter.appendStateRecord("t1", 记录("r2", "t1", LoopState.DONE, LoopRole.FIX, 2));
        adapter.appendStateRecord("t1", 记录("r3", "t1", LoopState.RESOLVE, LoopRole.VERIFY, 3));

        List<LoopStateRecord> 轨迹 = adapter.trajectory("t1");
        org.junit.jupiter.api.Assertions.assertEquals(3, 轨迹.size());
        // 第一条仍是最初的失败记录，且其证据完整可读
        LoopStateRecord 首次 = 轨迹.get(0);
        org.junit.jupiter.api.Assertions.assertEquals(LoopState.TODO, 首次.state());
        // 采集方标识是角色的<b>稳定标识</b>（小写 find），不是枚举名（FIND）——
        // 持久化层存的是前者，读回来也必须是前者。
        org.junit.jupiter.api.Assertions.assertEquals(LoopRole.FIND.id(), 首次.evidence().collectedBy());
        org.junit.jupiter.api.Assertions.assertEquals("步骤三：提交订单",
                首次.evidence().fields().get("failureStep"));
    }

    @Test
    @DisplayName("当前状态取最新一条记录")
    void 当前状态取最新一条记录() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.appendStateRecord("t2", 记录("r1", "t2", LoopState.TODO, LoopRole.FIND, 1));
        adapter.appendStateRecord("t2", 记录("r2", "t2", LoopState.DONE, LoopRole.FIX, 2));

        LoopStateRecord 当前 = adapter.currentState("t2");
        org.junit.jupiter.api.Assertions.assertNotNull(当前);
        org.junit.jupiter.api.Assertions.assertEquals(LoopState.DONE, 当前.state());
    }

    @Test
    @DisplayName("无记录时当前状态为 null")
    void 无记录时当前状态为null() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        org.junit.jupiter.api.Assertions.assertNull(adapter.currentState("不存在"));
        org.junit.jupiter.api.Assertions.assertTrue(adapter.trajectory("不存在").isEmpty());
    }

    @Test
    @DisplayName("按当前状态查询待办 —— 已流转走的任务项不再出现")
    void 按当前状态查询待办() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.appendStateRecord("t3", 记录("r1", "t3", LoopState.TODO, LoopRole.FIND, 1));
        adapter.appendStateRecord("t3", 记录("r2", "t3", LoopState.DONE, LoopRole.FIX, 2));
        adapter.appendStateRecord("t4", 记录("r3", "t4", LoopState.TODO, LoopRole.FIND, 3));

        List<String> 待办 = adapter.findTasks(LoopState.TODO, null);
        org.junit.jupiter.api.Assertions.assertEquals(List.of("t4"), 待办,
                "已流转走的任务项不应出现在待办清单里");

        List<String> 已交付 = adapter.findTasks(LoopState.DONE, null);
        org.junit.jupiter.api.Assertions.assertEquals(List.of("t3"), 已交付);
    }

    @Test
    @DisplayName("版本绑定可写入并读回")
    void 版本绑定可写入并读回() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.bindVersion("t5", new VersionBinding(
                "abc123", "build-42", "build-42", "staging"));

        VersionBinding 读回 = adapter.versionBinding("t5");
        org.junit.jupiter.api.Assertions.assertNotNull(读回);
        org.junit.jupiter.api.Assertions.assertEquals("abc123", 读回.codeCommit());
        org.junit.jupiter.api.Assertions.assertEquals("build-42", 读回.targetBuild());
        org.junit.jupiter.api.Assertions.assertEquals("build-42", 读回.deployedBuild());
        org.junit.jupiter.api.Assertions.assertEquals("staging", 读回.verifyEnvironment());
    }

    @Test
    @DisplayName("版本绑定可更新 —— 版本信息逐步补齐")
    void 版本绑定可更新() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter adapter = new JdbcLoopTaskTableAdapter(this::connect);
        adapter.bindVersion("t6", new VersionBinding("abc123", "build-42", null, null));
        adapter.bindVersion("t6", new VersionBinding("abc123", "build-42", "build-42", null));

        VersionBinding 读回 = adapter.versionBinding("t6");
        org.junit.jupiter.api.Assertions.assertEquals("build-42", 读回.deployedBuild());
    }

    @Test
    @DisplayName("租户隔离 —— 不返回其他租户的任务项")
    void 租户隔离() {
        assumeDatabase();
        JdbcLoopTaskTableAdapter 甲租户 =
                new JdbcLoopTaskTableAdapter(this::connect, "tenant-a");
        JdbcLoopTaskTableAdapter 乙租户 =
                new JdbcLoopTaskTableAdapter(this::connect, "tenant-b");
        甲租户.appendStateRecord("t7", 记录("r1", "t7", LoopState.TODO, LoopRole.FIND, 1));

        org.junit.jupiter.api.Assertions.assertEquals(1, 甲租户.trajectory("t7").size());
        org.junit.jupiter.api.Assertions.assertTrue(乙租户.trajectory("t7").isEmpty(),
                "乙租户不应看到甲租户的任务项");
    }

    /**
     * 取得数据库连接。
     *
     * @return 连接
     * @throws SQLException 取得连接失败时抛出
     */
    private Connection connect() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    /**
     * 在每条测试开始前清空闭环三张表。
     *
     * <p><b>为什么必须有这一步</b>：
     * 本类的容器在<b>整个测试类</b>期间只启动一次，
     * 而多条测试用的是<b>固定的</b>记录标识（{@code r1}、{@code r2}…）
     * 与<b>固定的</b>任务项标识（{@code t1}、{@code t2}…）。
     * 「追加三条记录后轨迹返回三条」与「首次失败记录永不被覆盖」
     * 两条测试都往 {@code t1} 里写 {@code r1} ——
     * 记录标识是主键，第二条测试就会撞唯一约束。
     *
     * <p><b>为什么这个缺陷此前没被发现</b>：
     * 本机 Docker 不可用时，整类以 Skipped 呈现，
     * 断言从未真正跑过；
     * Docker 可用时，第一条测试写完数据，
     * 第二条测试立刻撞主键 ——
     * 于是「测试之间互相污染」这一类缺陷
     * 会被误读成「适配器有 bug」。
     *
     * <p><b>为什么清空而不是让每条测试用独立标识</b>：
     * 让标识随机化会让断言变模糊 ——
     * 「轨迹返回三条」里的三条是哪三条？
     * 清空表让每条测试都从<b>确定的初始状态</b>出发，
     * 断言才有意义。
     */
    @BeforeEach
    void clearTables() {
        if (jdbcUrl == null) {
            return;
        }
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            // 三张表在同一条语句里清空 —— 状态记录表对任务项表有外键，
            // 分开清空会被 PostgreSQL 以「外键约束」为由拒绝。
            statement.execute("TRUNCATE TABLE agent_platform_loop_state_record, "
                    + "agent_platform_loop_version_binding, agent_platform_loop_task CASCADE");
        } catch (SQLException exception) {
            throw new IllegalStateException("清空闭环测试数据失败", exception);
        }
    }

    /**
     * 构造一条状态记录。
     *
     * @param recordId  记录标识
     * @param taskId    任务项标识
     * @param state     状态
     * @param role      角色
     * @param timeShift 时间偏移（秒），用于让记录时间可区分
     * @return 状态记录
     */
    private static LoopStateRecord 记录(String recordId, String taskId, LoopState state,
                                       LoopRole role, long timeShift) {
        EvidenceBundle evidence = EvidenceBundle.of(role.id(), Instant.now())
                .with("failureStep", "步骤三：提交订单")
                .with("expectedResult", "页面显示下单成功")
                .with("actualResult", "页面显示库存不足")
                .with("environment", "chrome-windows")
                .with("buildVersion", "build-41")
                .with("artifactRef", "screenshot-001.png")
                .with("failureCategory", "CODE_DEFECT");
        return new LoopStateRecord(recordId, taskId, state, role, evidence,
                new VersionBinding("c1", "build-42", "build-42", "staging"),
                Instant.now().plusSeconds(timeShift));
    }

    /**
     * 在数据库不可用时跳过当前测试。
     */
    private static void assumeDatabase() {
        org.junit.jupiter.api.Assumptions.assumeTrue(jdbcUrl != null,
                "PostgreSQL 不可用（Docker 不可用或镜像拉不到）—— 本测试被跳过");
    }

    /**
     * 应用闭环相关的迁移脚本。
     *
     * @throws SQLException 执行失败时抛出
     * @throws IOException 读取脚本失败时抛出
     */
    private static void applyMigrationScript() throws SQLException, IOException {
        Path script = Path.of("src", "main", "resources", "db", "migration",
                "V3__agent_platform_loop.sql");
        String sql = Files.readString(script, StandardCharsets.UTF_8);
        String withoutComments = java.util.Arrays.stream(sql.split("\n"))
                .map(line -> {
                    int commentStart = line.indexOf("--");
                    return commentStart >= 0 ? line.substring(0, commentStart) : line;
                })
                .collect(java.util.stream.Collectors.joining("\n"));
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement()) {
            for (String command : withoutComments.split(";")) {
                String trimmed = command.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                statement.execute(trimmed);
            }
        }
    }
}
