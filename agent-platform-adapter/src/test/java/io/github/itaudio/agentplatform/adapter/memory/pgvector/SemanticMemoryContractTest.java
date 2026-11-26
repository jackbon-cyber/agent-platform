package io.github.itaudio.agentplatform.adapter.memory.pgvector;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.vector.H2Dialect;
import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.SemanticMemoryContract;
import io.github.itaudio.agentplatform.adapter.memory.mem0.Mem0SemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.memory.InMemorySemanticMemoryAdapter;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorSemanticMemoryAdapter;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Optional;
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

    /**
     * 契约测试跑完后登记本端口已验证的实现。
     *
     * <p><b>为什么要登记</b>：门禁按「已验证实现清单」核对本次装配选中的实现。
     * 不登记的实现会被门禁拒绝进入装配 —— 这正是「新增实现却忘了加进契约测试」
     * 应当被拦住的情形。
     */
    @org.junit.jupiter.api.AfterAll
    void registerVerifiedImplementations() {
        for (String implementationId : List.of(
                InMemorySemanticMemoryAdapter.IMPLEMENTATION_ID,
                Mem0SemanticMemoryAdapter.IMPLEMENTATION_ID,
                PgVectorSemanticMemoryAdapter.IMPLEMENTATION_ID)) {
            ContractVerificationRegistry.markVerified("memory.semantic", implementationId);
        }
    }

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
                        new SemanticMemoryContract.Fixture(this::newPgVectorStore)),
                Arguments.of(
                        "Mem0SemanticMemoryAdapter（生产实现）",
                        new SemanticMemoryContract.Fixture(this::newMem0Store)));
    }

    /**
     * 创建一个 mem0 语义记忆存储 —— 连到内存态的假 mem0 服务端。
     *
     * <p><b>为什么用假服务端而不是真实 mem0</b>：
     * 本机没有可用的 mem0 服务，而 D10 明确「无环境验证的适配代码是负债」。
     * 假服务端让适配器的请求构造、作用域下推与错误映射
     * 在<b>始终执行</b>的测试中被验证 ——
     * 契约断言本身（作用域隔离、软删除、归并不丢信息）与服务端实现无关。
     *
     * @param scopeResolver 作用域解析器
     * @return 语义记忆存储
     */
    private Mem0SemanticMemoryAdapter newMem0Store(ScopeResolver scopeResolver) {
        return new Mem0SemanticMemoryAdapter(
                new InMemoryMem0SemanticClient(),
                scopeResolver,
                new LexicalBagEmbeddingStrategy(DIMENSIONS));
    }

    /**
     * 内存态的假 mem0 语义记忆服务端。
     *
     * <p><b>为什么作用域过滤在服务端做</b>：
     * 若假服务端不过滤、让适配器自己过滤，
     * 测到的就不是「过滤是否下推到服务端」，而是另一条（更弱的）实现路径。
     */
    private static final class InMemoryMem0SemanticClient
            implements Mem0SemanticMemoryAdapter.Mem0SemanticClient {

        /** 服务端存储的记忆条目 —— 按标识索引。 */
        private final java.util.Map<String, Mem0Entry> entries = new java.util.LinkedHashMap<>();

        @Override
        public void add(Mem0SemanticMemoryAdapter.Mem0SemanticClient.AddRequest request) {
            entries.put(request.id(), new Mem0Entry(
                    request.id(), request.content(), request.tenantId(),
                    request.ownerKey(), request.weight(), request.createdAt(), false));
        }

        @Override
        public List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> search(
                float[] queryVector, int topK, String tenantId, String ownerKey) {
            List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> hits =
                    new java.util.ArrayList<>();
            for (Mem0Entry entry : entries.values()) {
                if (!entry.archived() && entry.matchesScope(tenantId, ownerKey)) {
                    hits.add(entry.toMemoryEntry());
                }
            }
            return hits.size() <= topK ? hits : hits.subList(0, topK);
        }

        @Override
        public Optional<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> find(
                String id, String tenantId, String ownerKey) {
            Mem0Entry entry = entries.get(id);
            if (entry == null || !entry.matchesScope(tenantId, ownerKey)) {
                return Optional.empty();
            }
            return Optional.of(entry.toMemoryEntry());
        }

        @Override
        public List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> findAll(
                List<String> ids, String tenantId, String ownerKey) {
            List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> found =
                    new java.util.ArrayList<>();
            for (String id : ids) {
                find(id, tenantId, ownerKey).ifPresent(found::add);
            }
            return found;
        }

        @Override
        public boolean forget(String id, String tenantId, String ownerKey) {
            Mem0Entry entry = entries.get(id);
            if (entry == null || !entry.matchesScope(tenantId, ownerKey)) {
                // 别的作用域 —— 服务端拒绝删除。
                return false;
            }
            entries.put(id, entry.asArchived());
            return true;
        }

        @Override
        public List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> listArchived(
                int topK, String tenantId, String ownerKey) {
            List<Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry> archived =
                    new java.util.ArrayList<>();
            for (Mem0Entry entry : entries.values()) {
                if (entry.archived() && entry.matchesScope(tenantId, ownerKey)) {
                    archived.add(entry.toMemoryEntry());
                }
            }
            return archived.size() <= topK ? archived : archived.subList(0, topK);
        }
    }

    /**
     * 服务端的一条记忆条目。
     *
     * @param id        记录标识
     * @param content   记忆内容
     * @param tenantId  租户标识
     * @param ownerKey  归属主体标识
     * @param weight    权重
     * @param createdAt 创建时间
     * @param archived  是否已归档
     */
    private record Mem0Entry(
            String id,
            String content,
            String tenantId,
            String ownerKey,
            double weight,
            java.time.Instant createdAt,
            boolean archived) {

        /**
         * 判断本条目是否属于给定作用域。
         *
         * @param expectedTenantId 期望的租户标识
         * @param expectedOwnerKey 期望的归属主体标识
         * @return 属于该作用域时返回 {@code true}
         */
        boolean matchesScope(String expectedTenantId, String expectedOwnerKey) {
            return tenantId.equals(expectedTenantId) && ownerKey.equals(expectedOwnerKey);
        }

        /**
         * 转为客户端的条目形态。
         *
         * @return 客户端条目
         */
        Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry toMemoryEntry() {
            return new Mem0SemanticMemoryAdapter.Mem0SemanticClient.MemoryEntry(
                    id, content, weight, createdAt);
        }

        /**
         * 返回已归档的副本。
         *
         * @return 归档副本
         */
        Mem0Entry asArchived() {
            return new Mem0Entry(id, content, tenantId, ownerKey, weight, createdAt, true);
        }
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
                    + " FOR \"io.github.itaudio.agentplatform.adapter.memory.pgvector."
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
