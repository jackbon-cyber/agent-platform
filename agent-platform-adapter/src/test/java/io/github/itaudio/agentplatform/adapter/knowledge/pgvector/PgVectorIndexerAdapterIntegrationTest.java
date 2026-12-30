package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.KnowledgeIndexerContract;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter;
import io.github.itaudio.agentplatform.spi.knowledge.IndexingResult;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * PostgreSQL + pgvector 知识索引适配器的集成测试。
 *
 * <p><b>为什么这个测试类存在</b>：
 * {@code KnowledgeIndexerContract} 断言的是「实现之间行为一致」，
 * 但它<b>不验证 pgvector 专属路径</b> ——
 * {@code CREATE EXTENSION vector}、{@code vector(1536)} 原生列类型、
 * {@code ON CONFLICT ... DO UPDATE} 的 upsert 语义、
 * {@code float4[]} 到 {@code vector} 的绑定路径。
 * 这些路径只有真实 pgvector 能执行，
 * 而 upsert 的 SQL 恰恰是最容易写错的地方 ——
 * 写错时的症状是「重复摄取产生副本」，
 * 而副本在检索结果里表现为「同一段内容出现两次」。
 *
 * <p><b>条件执行</b>：Docker 不可用或镜像拉不到时，
 * 每条测试明确标记为跳过（{@code Skipped}），
 * 在 surefire 报告里可见 —— 而不是「类根本没被发现」。
 */
class PgVectorIndexerAdapterIntegrationTest {

    /** 向量维度 —— 必须与迁移脚本里的 vector(1536) 一致。 */
    private static final int DIMENSIONS = PgVectorIndexerAdapter.MIGRATION_VECTOR_DIMENSIONS;

    /** pgvector 容器 —— 惰性启动，启动失败则整类跳过。 */
    private static PostgreSQLContainer<?> postgres;

    /** 数据库连接 URL。 */
    private static String jdbcUrl;

    /** 数据库用户。 */
    private static String username;

    /** 数据库密码。 */
    private static String password;

    @BeforeAll
    static void prepareDatabase() {
        try {
            if (!DockerClientFactory.instance().isDockerAvailable()) {
                return;
            }
            postgres = new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg16"))
                    .withDatabaseName("agent_platform")
                    .withUsername("agent")
                    .withPassword("agent")
                    .withStartupTimeout(java.time.Duration.ofMinutes(3))
                    .withTmpFs(java.util.Map.of("/var/lib/postgresql/data", "rw"));
            postgres.start();
            jdbcUrl = postgres.getJdbcUrl();
            username = postgres.getUsername();
            password = postgres.getPassword();
            applyMigrationScript();
        } catch (RuntimeException | SQLException | IOException exception) {
            // 环境不可用 —— 不抛异常，让每条测试以 Skipped 呈现「环境限制」这个事实。
            System.err.println("[PgVectorIndexer] 环境准备失败，测试将跳过: "
                    + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            postgres = null;
            jdbcUrl = null;
        }
    }

    @AfterAll
    static void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void cleanTable() throws SQLException {
        if (jdbcUrl == null) {
            return;
        }
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM " + PgVectorRetrieverAdapter.TABLE_NAME);
        }
    }

    /**
     * 假定 pgvector 环境可用，否则跳过当前测试。
     */
    private static void assumePgVectorAvailable() {
        assumeTrue(postgres != null && jdbcUrl != null,
                "pgvector 环境不可用（Docker 不可用或 pgvector/postgres 镜像拉不到）");
    }

    @Test
    @DisplayName("索引写入的文档可被向量检索回 —— 写入与读取共用同一张表")
    void indexedDocumentIsRetrievableByTheRetriever() {
        assumePgVectorAvailable();
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeIndexerContract.CONTENT, Map.of())));

        PgVectorRetrieverAdapter retriever = newRetriever();
        List<io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit> hits = retriever.retrieve(
                io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery.of(
                        KnowledgeIndexerContract.KNOWLEDGE_ID,
                        KnowledgeIndexerContract.CONTENT, 10,
                        io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode.VECTOR));

        assertThat(hits)
                .as("索引端口写入的文档必须能被检索端口读到 —— 两个端口共用同一张表")
                .isNotEmpty();
        assertThat(hits.get(0).sourceId()).isEqualTo("contract-source");
    }

    @Test
    @DisplayName("重复索引同一来源标识执行更新而非新增副本 —— upsert 在数据库侧生效")
    void repeatedIndexUpdatesInsteadOfDuplicating() throws SQLException {
        assumePgVectorAvailable();
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source", "第一版内容", Map.of())));
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source", "第二版内容", Map.of())));

        assertThat(countRows(KnowledgeIndexerContract.KNOWLEDGE_ID))
                .as("重复索引同一来源标识不得产生副本 —— 副本会让检索结果里同一内容出现两次")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("重建后文档仍可查 —— 重建是重新生成向量而不是清空知识库")
    void rebuildKeepsDocumentsQueryable() throws SQLException {
        assumePgVectorAvailable();
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeIndexerContract.CONTENT, Map.of())));

        IndexingResult rebuilt = indexer.rebuild(KnowledgeIndexerContract.KNOWLEDGE_ID);

        assertThat(rebuilt.fullySucceeded())
                .as("重建必须成功")
                .isTrue();
        assertThat(countRows(KnowledgeIndexerContract.KNOWLEDGE_ID))
                .as("重建后文档必须仍然存在 —— 重建不是清空")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("删除只影响被点名的来源标识")
    void deleteRemovesOnlyNamedSources() throws SQLException {
        assumePgVectorAvailable();
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument(KnowledgeIndexerContract.SOURCE_ID,
                        KnowledgeIndexerContract.CONTENT, Map.of()),
                new KnowledgeDocument(KnowledgeIndexerContract.OTHER_SOURCE_ID,
                        KnowledgeIndexerContract.OTHER_CONTENT, Map.of())));

        int removed = indexer.delete(
                KnowledgeIndexerContract.KNOWLEDGE_ID, List.of(KnowledgeIndexerContract.SOURCE_ID));

        assertThat(removed).isEqualTo(1);
        assertThat(countRows(KnowledgeIndexerContract.KNOWLEDGE_ID)).isEqualTo(1);
    }

    @Test
    @DisplayName("生产实现通过知识索引契约的全部断言")
    void productionImplementationPassesTheContract() throws SQLException {
        assumePgVectorAvailable();
        PgVectorIndexerAdapter populated = newIndexer();

        KnowledgeIndexerContract.verify(new KnowledgeIndexerContract.Fixture(
                populated,
                newIndexer(),
                (knowledgeId, sourceId) -> {
                    try {
                        return countRowsOfSource(knowledgeId, sourceId);
                    } catch (SQLException exception) {
                        // 计数口径由夹具提供，而夹具的函数式出口不允许抛受检异常 ——
                        // 因此这里把它转成运行期异常，让断言立刻失败并保留原始原因。
                        throw new IllegalStateException(
                                "统计知识库 " + knowledgeId + " 的来源 " + sourceId + " 失败: "
                                        + exception.getMessage(),
                                exception);
                    }
                }));

        // 契约断言跑过了 —— 此刻才登记「该实现已验证」。
        //
        // 【为什么登记放在断言之后】
        // 登记是给生产门禁看的凭据，说的是「这个实现通过了契约」。
        // 若在环境不可用时也登记，那份凭据就变成了谎言。
        ContractVerificationRegistry.markVerified(
                "knowledge.indexer", PgVectorIndexerAdapter.IMPLEMENTATION_ID);
    }

    /**
     * 统计某知识库下的索引条目数。
     *
     * @param knowledgeId 知识库标识
     * @return 条目数
     * @throws SQLException 查询失败时抛出
     */
    private static int countRows(String knowledgeId) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT COUNT(*) FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                                + " WHERE knowledge_id = '" + knowledgeId + "'")) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    /**
     * 统计某知识库下某来源标识的生效条数。
     *
     * @param knowledgeId 知识库标识
     * @param sourceId    来源标识
     * @return 条目数
     * @throws SQLException 查询失败时抛出
     */
    private static int countRowsOfSource(String knowledgeId, String sourceId) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT COUNT(*) FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                                + " WHERE knowledge_id = '" + knowledgeId
                                + "' AND source_id = '" + sourceId + "'")) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    /**
     * 创建一个连到测试库的知识索引适配器。
     *
     * @return 适配器
     */
    private static PgVectorIndexerAdapter newIndexer() {
        return new PgVectorIndexerAdapter(
                () -> DriverManager.getConnection(jdbcUrl, username, password),
                new LexicalBagEmbeddingStrategy(DIMENSIONS));
    }

    /**
     * 创建一个连到测试库的知识检索适配器 —— 用于验证两个端口共用同一张表。
     *
     * @return 适配器
     */
    private static PgVectorRetrieverAdapter newRetriever() {
        return new PgVectorRetrieverAdapter(
                () -> DriverManager.getConnection(jdbcUrl, username, password),
                new LexicalBagEmbeddingStrategy(DIMENSIONS));
    }

    /**
     * 应用知识文档表的迁移脚本。
     *
     * @throws IOException 读取脚本失败时抛出
     * @throws SQLException 执行脚本失败时抛出
     */
    private static void applyMigrationScript() throws IOException, SQLException {
        Path script = Path.of("src", "main", "resources", "db", "migration",
                "V2__agent_platform_knowledge.sql");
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
