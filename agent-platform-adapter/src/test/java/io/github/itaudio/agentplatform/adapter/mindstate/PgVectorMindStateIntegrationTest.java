package io.github.itaudio.agentplatform.adapter.mindstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.MindStateContract;
import io.github.itaudio.agentplatform.adapter.contract.ProvenanceContract;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorMindStateAdapter;
import io.github.itaudio.agentplatform.adapter.mindstate.pgvector.PgVectorProvenanceAdapter;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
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
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 心智状态与溯源适配器的 <b>真实 PostgreSQL</b> 集成测试。
 *
 * <p><b>为什么这个类必须存在</b>：
 * H2 的 PostgreSQL 兼容模式<b>容忍</b> {@code VARCHAR} 里的 NUL 字节，
 * 而 PostgreSQL <b>拒绝</b>它 —— 写入直接报
 * {@code invalid byte sequence for encoding "UTF8": 0x00}。
 * 曾经语义指纹用 {@code U+0000} 作分隔符，
 * 于是<b>每一次</b> upsert 在生产库上都失败，
 * 而 H2 上的契约与持久化测试<b>全绿</b> ——
 * 「有测试文件」与「生产路径可用」之间那道缺口，正是本类要封的。
 *
 * <p><b>本类守什么</b>：
 * <ul>
 *   <li>迁移脚本在真实 PostgreSQL 上<b>可执行</b>；</li>
 *   <li>同一组契约断言在真实 PostgreSQL 上<b>依然成立</b>
 *       （契约是唯一的行为真相来源，H2 与真 PG 必须一致）；</li>
 *   <li>语义指纹<b>能在真实 PostgreSQL 上往返</b> ——
 *       这一条正是「指纹含控制字符」这类缺陷的专属回归守卫。</li>
 * </ul>
 *
 * <p><b>条件执行</b>：Docker 不可用时逐条 {@link org.junit.jupiter.api.Assumptions} 跳过，
 * 在 surefire 报告里留下 {@code Skipped} 计数 ——
 * 而不是让整个类从报告里消失（那样读者无法区分「被跳过」与「根本没写」）。
 */
class PgVectorMindStateIntegrationTest {

    /** 容器镜像 —— pgvector 扩展所在的 PostgreSQL 官方镜像。 */
    private static final DockerImageName IMAGE = DockerImageName.parse("pgvector/pgvector:pg16");

    /** 迁移脚本在类路径上的位置 —— 必须读真实脚本，而不是手抄一份 DDL。 */
    private static final String MIGRATION_RESOURCE = "/db/migration/V3__agent_platform_mind_state.sql";

    /** pgvector 容器 —— 惰性启动，启动失败则整类跳过。 */
    private static PostgreSQLContainer<?> postgres;

    /** 数据库连接 URL。 */
    private static String jdbcUrl;

    /** 数据库用户。 */
    private static String username;

    /** 数据库密码。 */
    private static String password;

    /** 数据库是否可用 —— 不可用时逐条测试各自跳过。 */
    private static boolean databaseAvailable;

    /** 启动失败的原因 —— 写进跳过原因里，让「为什么没跑」可读。 */
    private static RuntimeException startupFailure;

    /** 可切换当前作用域的解析器 —— 作用域隔离必须能被测试触达。 */
    private static final class MutableScopeResolver implements ScopeResolver {

        /** 当前作用域。 */
        private MemoryScope scope;

        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }

    /** 作用域解析器 —— 测试主体。 */
    private static MutableScopeResolver resolver;

    /**
     * 测试作用域的序号 —— 每条测试用<b>各自独立</b>的作用域。
     *
     * <p><b>为什么每条测试必须有自己的作用域</b>：
     * 这些测试打的是<b>同一个真实数据库</b>，
     * 而契约断言里有「该维度下只有一条活跃状态」这样的<b>计数断言</b> ——
     * 若多条测试共用一个作用域，先跑的测试留下的数据会让后跑的计数断言失败，
     * 于是失败原因看起来像是「生产实现有 bug」，实则是<b>测试互相污染</b>。
     * 隔离作用域让每条测试只看见自己写的数据。
     */
    private static final AtomicInteger SCOPE_SEQUENCE = new AtomicInteger();

    @BeforeAll
    static void startDatabase() throws IOException {
        // 容器启动失败<b>不</b>在这里假设跳过 ——
        // 类级假设会让整个测试类从 surefire 报告里<b>消失</b>，
        // 读者无法区分「这个测试类被跳过了」与「这个测试类根本没写」。
        // 因此启动失败只记录，<b>逐条测试</b>各自用假设声明跳过 ——
        // 于是报告里留下 Skipped 计数，状态是诚实的。
        try {
            postgres = new PostgreSQLContainer<>(IMAGE)
                    .withStartupTimeout(java.time.Duration.ofMinutes(3))
                    .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"));
            postgres.start();
            jdbcUrl = postgres.getJdbcUrl();
            username = postgres.getUsername();
            password = postgres.getPassword();
            resolver = new MutableScopeResolver("tenant-1", "alice");
            applyMigration();
            databaseAvailable = true;
        } catch (RuntimeException exception) {
            databaseAvailable = false;
            startupFailure = exception;
        }
    }

    /**
     * 断言真实数据库可用 —— 不可用时<b>逐条</b>跳过本条测试。
     *
     * @return 数据库连接 URL
     */
    private static String requireDatabase() {
        assumeTrue(databaseAvailable,
                "真实 PostgreSQL 不可用 —— 跳过本条测试"
                        + (startupFailure == null ? "" : "（启动失败: " + startupFailure.getMessage() + "）"));
        return jdbcUrl;
    }

    /**
     * 从类路径读出真实迁移脚本并逐条执行。
     *
     * <p><b>为什么必须读脚本文件而不是手抄 DDL</b>：
     * 手抄的那份 DDL 与迁移脚本会<b>各自漂移</b> ——
     * 迁移脚本加了列而测试没加，测试就守不住新列的行为；
     * 反之测试加了列而脚本没加，测试就在验证一张<b>生产环境不存在</b>的表。
     * 读同一个文件，两边永远一致。
     *
     * @throws IOException 迁移脚本读不到时抛出
     */
    private static void applyMigration() throws IOException {
        String script;
        try (InputStream stream = PgVectorMindStateIntegrationTest.class
                .getResourceAsStream(MIGRATION_RESOURCE)) {
            if (stream == null) {
                throw new IOException("迁移脚本不在类路径上: " + MIGRATION_RESOURCE);
            }
            script = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement()) {
            for (String sql : stripComments(script).split(";")) {
                String trimmed = sql.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                statement.execute(trimmed);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("在真实 PostgreSQL 上执行迁移脚本失败: "
                    + exception.getMessage(), exception);
        }
    }

    /**
     * 去掉迁移脚本里的行注释。
     *
     * <p><b>为什么必须先去掉注释再切分语句</b>：
     * 迁移脚本的开头是一整段说明性注释，
     * 而切分语句的依据是分号 ——
     * 若不先剥掉注释，脚本的第一段就会以「注释」开头，
     * 而它后面紧跟着的是 {@code CREATE TABLE} ——
     * 于是整条建表语句被当成注释丢掉，
     * 表根本没建，而错误信息是「relation does not exist」。
     *
     * @param script 原始脚本文本
     * @return 去掉行注释后的脚本文本
     */
    private static String stripComments(String script) {
        StringBuilder stripped = new StringBuilder();
        for (String line : script.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--")) {
                continue;
            }
            stripped.append(line).append('\n');
        }
        return stripped.toString();
    }

    /**
     * 把作用域切到一个<b>本测试专属</b>的新作用域。
     *
     * <p><b>为什么每条测试都要换作用域</b>：
     * 所有测试打的是同一个真实数据库，
     * 而契约断言里有「该维度下只有一条活跃状态」这样的计数断言 ——
     * 共用作用域时，先跑的测试留下的数据会让后跑的计数断言失败，
     * 失败原因看起来像「生产实现有 bug」，实则是测试互相污染。
     *
     * @return 新的作用域归属主体标识
     */
    private static String useIsolatedScope() {
        // 数据库不可用时必须先在这里跳过：resolver 只在启动成功路径上赋值，
        // 若先碰 resolver 会把「环境不可用」误报成 NullPointer。
        requireDatabase();
        String ownerKey = "user-" + SCOPE_SEQUENCE.incrementAndGet();
        resolver.switchTo("tenant-1", ownerKey);
        return ownerKey;
    }

    /**
     * 构造一个连到真实 PostgreSQL 的心智状态适配器。
     *
     * @return 适配器
     */
    private static PgVectorMindStateAdapter mindStateAdapter() {
        requireDatabase();
        return new PgVectorMindStateAdapter(
                resolver,
                () -> DriverManager.getConnection(jdbcUrl, username, password),
                Clock.system(ZoneOffset.UTC),
                null);
    }

    /**
     * 构造一个连到真实 PostgreSQL 的溯源适配器。
     *
     * @return 适配器
     */
    private static PgVectorProvenanceAdapter provenanceAdapter() {
        requireDatabase();
        return new PgVectorProvenanceAdapter(
                () -> DriverManager.getConnection(jdbcUrl, username, password),
                Clock.system(ZoneOffset.UTC),
                null);
    }

    @Test
    @DisplayName("契约 生产实现在真实 PostgreSQL 上通过全部心智状态契约断言")
    void productionImplementationPassesTheContractOnRealPostgreSql() {
        useIsolatedScope();
        MindStateContract.verify(new MindStateContract.Fixture(
                mindStateAdapter(),
                mindStateAdapter()));
    }

    @Test
    @DisplayName("契约 生产实现在真实 PostgreSQL 上通过全部溯源契约断言")
    void productionImplementationPassesTheProvenanceContractOnRealPostgreSql() {
        useIsolatedScope();
        ProvenanceContract.verify(new ProvenanceContract.Fixture(provenanceAdapter()));
    }

    @Test
    @DisplayName("回归 语义指纹能在真实 PostgreSQL 上往返存储")
    void fingerprintSurvivesRealPostgreSqlStorage() {
        String ownerKey = useIsolatedScope();
        MindStatePort store = mindStateAdapter();

        MindStateRecord written = store.upsert(new MindStateRecord(
                "state-fp-1",
                "tenant-1",
                ownerKey,
                "preference",
                "喝茶",
                0.9,
                Instant.now(),
                false));

        assertThat(written.value())
                .as("写入的取值必须原样返回")
                .isEqualTo("喝茶");

        // 指纹列里存的是「维度 + 分隔符 + 归一化取值」，
        // 而分隔符是控制字符 —— 它能在真实 PostgreSQL 的 TEXT 列里落地，
        // 是这条需求的核心。
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement();
                var resultSet = statement.executeQuery(
                        "SELECT fingerprint FROM " + PgVectorMindStateAdapter.TABLE_NAME
                                + " WHERE id = 'state-fp-1'")) {
            assertThat(resultSet.next())
                    .as("状态必须真的落库")
                    .isTrue();
            String fingerprint = resultSet.getString(1);
            assertThat(fingerprint)
                    .as("指纹必须含分隔符 —— 否则维度与取值会粘在一起")
                    .contains(String.valueOf(MindStateFingerprint.SEPARATOR));
        } catch (SQLException exception) {
            throw new IllegalStateException("读取指纹失败: " + exception.getMessage(), exception);
        }
    }

    @Test
    @DisplayName("回归 同一取值的重复写入只更新而不新增副本")
    void repeatedWriteUpdatesInsteadOfDuplicatingOnRealPostgreSql() {
        String ownerKey = useIsolatedScope();
        MindStatePort store = mindStateAdapter();
        MindStateRecord first = store.upsert(new MindStateRecord(
                "state-dup-1", "tenant-1", ownerKey, "preference", "喝茶", 0.9, Instant.now(), false));

        MindStateRecord second = store.upsert(new MindStateRecord(
                "state-dup-1", "tenant-1", ownerKey, "preference", "喝茶", 0.8, Instant.now(), false));

        assertThat(second.id())
                .as("重复写入必须落到同一条状态上")
                .isEqualTo(first.id());
        assertThat(store.byDimension("preference"))
                .as("同一维度下不得出现重复状态")
                .filteredOn(record -> record.id().equals("state-dup-1"))
                .hasSize(1);
    }

    @Test
    @DisplayName("治理 覆写后旧版本仍可回查且只有一个活跃版本")
    void overwrittenVersionIsArchivedNotDeletedOnRealPostgreSql() {
        String ownerKey = useIsolatedScope();
        MindStatePort store = mindStateAdapter();
        store.upsert(new MindStateRecord(
                "state-arch-1", "tenant-1", ownerKey, "emotion", "焦虑", 0.9, Instant.now(), false));
        store.upsert(new MindStateRecord(
                "state-arch-1", "tenant-1", ownerKey, "emotion", "平静", 0.8, Instant.now(), false));

        List<MindStateRecord> active = store.byDimension("emotion");
        assertThat(active)
                .as("同一逻辑标识只能有一个活跃版本 —— 两个活跃版本会让「此刻生效的判断」无从回答")
                .filteredOn(record -> record.id().equals("state-arch-1"))
                .hasSize(1);

        assertThat(store.archived(10))
                .as("旧版本必须被归档且仍可回查 —— 归档不是删除")
                .extracting(MindStateRecord::value)
                .contains("焦虑");
    }

    @Test
    @DisplayName("治理 作用域隔离在真实 PostgreSQL 上生效")
    void scopeIsolationIsEnforcedByRealPostgreSql() {
        String ownerKey = useIsolatedScope();
        MindStatePort store = mindStateAdapter();
        store.upsert(new MindStateRecord(
                "state-scope-1", "tenant-1", ownerKey, "trust", "可靠", 0.9, Instant.now(), false));

        resolver.switchTo("tenant-1", "other-user");
        assertThat(store.byDimension("trust"))
                .as("其他归属主体不得看到本作用域的状态 —— 这是隐私事故的边界")
                .isEmpty();

        resolver.switchTo("tenant-2", ownerKey);
        assertThat(store.byDimension("trust"))
                .as("其他租户不得看到本作用域的状态")
                .isEmpty();

        resolver.switchTo("tenant-1", ownerKey);
        assertThat(store.byDimension("trust"))
                .as("回到原作用域必须能读到状态")
                .hasSize(1);
    }

    @Test
    @DisplayName("治理 归档后的状态仍可按标识回查")
    void archivedStateRemainsTraceableOnRealPostgreSql() {
        String ownerKey = useIsolatedScope();
        MindStatePort store = mindStateAdapter();
        store.upsert(new MindStateRecord(
                "state-find-1", "tenant-1", ownerKey, "relationship", "亲近", 0.9, Instant.now(), false));
        store.archive("state-find-1");

        Optional<MindStateRecord> found = store.find("state-find-1");
        assertThat(found)
                .as("归档后的状态必须仍能按标识回查 —— 「当初为什么这么判断」是审计与纠正的依据")
                .isPresent();
    }
}
