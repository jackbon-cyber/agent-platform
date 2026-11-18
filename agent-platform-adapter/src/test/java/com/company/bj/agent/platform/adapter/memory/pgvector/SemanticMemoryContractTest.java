package com.company.bj.agent.platform.adapter.memory.pgvector;

import static org.assertj.core.api.Assertions.assertThat;

import com.company.bj.agent.platform.adapter.contract.SemanticMemoryContract;
import com.company.bj.agent.platform.adapter.memory.memory.InMemorySemanticMemoryAdapter;
import com.company.bj.agent.platform.spi.memory.LexicalBagEmbeddingStrategy;
import com.company.bj.agent.platform.spi.memory.ScopeResolver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 语义记忆存储端口的契约测试运行器 —— 把全部实现喂进同一组契约断言。
 *
 * <p>这就是 spec「同一端口的多个实现通过同一组契约测试」的落点：
 * 新增一个实现只需在本类的 implementations() 里加一条，
 * 它就自动受 SemanticMemoryContract 的全部断言约束。
 *
 * <p>为什么 pgvector 实现用 H2 方言跑：
 * 生产实现依赖 pgvector/postgres 镜像 ——
 * 本机拉不到时整类测试会被跳过，
 * 那样「作用域过滤在数据库侧强制执行」这条安全边界
 * 实际就从未被验证过。
 * 借用既有 H2Dialect，让同一套作用域过滤与软删除语义
 * 在真实 SQL 引擎上始终执行 ——
 * pgvector 专属的余弦距离算子由既有的 SQL 结构守护测试覆盖，
 * 不在本契约的职责范围内。
 *
 * <p>为什么本类位于 pgvector 包：
 * H2Dialect 与表名都是包级可见的测试接缝，
 * 放在同包才能直接复用 —— 而不必把它们提升为公开 API。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SemanticMemoryContractTest {

    /** 向量维度 —— 与迁移脚本的 vector(1536) 一致。 */
    private static final int DIMENSIONS = PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS;

    /** 数据库连接 URL —— 每个用例一份独立内存库。 */
    private String jdbcUrl;

    @ParameterizedTest(name = "语义记忆契约 · {0}")
    @MethodSource("implementations")
    @DisplayName("契约 全部语义记忆实现通过同一组契约断言")
    void everyImplementationPassesTheSameContract(
            String implementationName, SemanticMemoryContract.Fixture fixture) {
        SemanticMemoryContract.verify(fixture);
    }

    /**
     * 全部语义记忆实现 —— 新增实现只需在这里加一条。
     *
     * @return 实现清单
     */
    Stream<Arguments> implementations() {
        return Stream.of(
                Arguments.of(
                        "InMemorySemanticMemoryAdapter（降级实现）",
                        new SemanticMemoryContract.Fixture(
                                InMemorySemanticMemoryAdapter::new)),
                Arguments.of(
                        "PgVectorSemanticMemoryAdapter（生产实现）",
                        new SemanticMemoryContract.Fixture(this::newPgVectorStore)));
    }

    /**
     * 创建一个 pgvector 语义记忆存储 —— 用 H2 方言跑在真实 SQL 引擎上。
     *
     * @param scopeResolver 作用域解析器
     * @return 语义记忆存储
     */
    private PgVectorSemanticMemoryAdapter newPgVectorStore(ScopeResolver scopeResolver) {
        return new PgVectorSemanticMemoryAdapter(
                scopeResolver,
                () -> DriverManager.getConnection(jdbcUrl),
                DIMENSIONS,
                java.time.Clock.systemUTC(),
                new LexicalBagEmbeddingStrategy(DIMENSIONS),
                H2Dialect.INSTANCE);
    }

    /**
     * 准备一个干净的内存数据库 —— 表结构与既有持久化测试一致。
     *
     * @throws SQLException 数据库准备失败时抛出
     */
    @BeforeEach
    void prepareDatabase() throws SQLException {
        jdbcUrl = "jdbc:h2:mem:semantic_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE ALIAS IF NOT EXISTS "
                    + H2Dialect.COSINE_DISTANCE_FUNCTION
                    + " FOR \"com.company.bj.agent.platform.adapter.memory.pgvector."
                    + "H2DialectTestSupport.cosineDistance\"");
            statement.execute("DROP TABLE IF EXISTS " + PgVectorLongTermStore.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorLongTermStore.TABLE_NAME + " ("
                    + "id VARCHAR(64) NOT NULL PRIMARY KEY, "
                    + "tenant_id VARCHAR(128) NOT NULL, "
                    + "owner_key VARCHAR(128) NOT NULL, "
                    + "content VARCHAR(4096) NOT NULL, "
                    + "embedding REAL ARRAY NOT NULL, "
                    + "weight DOUBLE PRECISION NOT NULL DEFAULT 1.0, "
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "forgotten BOOLEAN NOT NULL DEFAULT FALSE)");
            statement.execute("CREATE INDEX ix_memory_scope ON "
                    + PgVectorLongTermStore.TABLE_NAME + " (tenant_id, owner_key)");
        }
        // 断言 H2 测试支撑类可被反射加载 —— 契约测试依赖它注册余弦距离函数。
        assertThat(H2DialectTestSupport.cosineDistance(new Float[] {1.0f}, new Float[] {1.0f}))
                .as("H2 余弦距离函数必须可用 —— 检索 SQL 依赖它")
                .isZero();
    }
}
