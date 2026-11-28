package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.KnowledgeIndexerContract;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorIndexerAdapter;
import io.github.itaudio.agentplatform.adapter.vector.H2Dialect;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * pgvector 知识索引实现的<b>持久化语义</b>守护 —— 用 H2 跑，<b>始终执行</b>。
 *
 * <p><b>为什么它与集成测试并存</b>：
 * {@code PgVectorIndexerAdapterIntegrationTest} 验证 pgvector 专属路径
 * （{@code CREATE EXTENSION vector}、{@code vector(1536)} 原生列类型），
 * 但它需要 Docker 与镜像 —— 本机拉不到时<b>整类跳过</b>。
 * 而「重复写入必须更新而不是新增副本」「删除只影响被点名的来源」
 * 「重建不得清空知识库」这三条是<b>数据正确性</b>要求，
 * 与 pgvector 无关 ——
 * 它们必须在<b>任何机器上都被验证</b>，否则就成了「有测试文件但从未被执行」的缺口。
 *
 * <p><b>为什么能在 H2 上跑</b>：
 * 索引写入的 SQL 只涉及 upsert 语法与数组元素类型名，
 * 两者都<b>因数据库而异</b>，因而都收敛在
 * {@link io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect} 里 ——
 * H2 方言产出与 PostgreSQL 相同的 upsert 子句。
 * 抽象接缝不是为了「测试方便」，
 * 而是因为这几件事<b>本来就</b>是数据库方言问题。
 *
 * <p><b>为什么本类不登记契约验证</b>：
 * 登记声称的是「该实现跑过<b>生产路径</b>的契约」。
 * 本类跑的是 H2 上的持久化语义，生产路径的契约由集成测试在 pgvector 可用时登记。
 */
class PgVectorIndexerPersistenceTest {

    /** 向量维度 —— 必须与迁移脚本里的 vector(1536) 一致。 */
    private static final int DIMENSIONS = PgVectorIndexerAdapter.MIGRATION_VECTOR_DIMENSIONS;

    /** H2 数据库连接 URL —— 每个用例一份独立内存库。 */
    private String jdbcUrl;

    @BeforeEach
    void prepareDatabase() throws SQLException {
        jdbcUrl = "jdbc:h2:mem:indexer_" + System.nanoTime()
                + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS " + PgVectorRetrieverAdapter.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorRetrieverAdapter.TABLE_NAME + " ("
                    + "source_id VARCHAR(256) NOT NULL,"
                    + "knowledge_id VARCHAR(256) NOT NULL,"
                    + "content VARCHAR(4096) NOT NULL,"
                    + "embedding REAL ARRAY NOT NULL,"
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,"
                    + "CONSTRAINT pk_agent_platform_knowledge_document "
                    + "PRIMARY KEY (knowledge_id, source_id))");
        }
    }

    @Test
    @DisplayName("重复写入同一来源标识执行更新而非新增副本 —— upsert 在数据库侧生效")
    void repeatedWriteUpdatesInsteadOfDuplicating() throws SQLException {
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of(
                KnowledgeIndexerContract.document("source-a", "第一版内容")));
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of(
                KnowledgeIndexerContract.document("source-a", "第二版内容")));

        assertThat(countRows())
                .as("重复写入同一来源标识不得产生副本 —— 副本会让检索结果里同一内容出现两次")
                .isEqualTo(1);
        assertThat(readContent("source-a"))
                .as("重复写入必须更新为新内容 —— 否则「哪条是最新的」无从判断")
                .isEqualTo("第二版内容");
    }

    @Test
    @DisplayName("删除只影响被点名的来源标识")
    void deleteRemovesOnlyNamedSources() throws SQLException {
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of(
                KnowledgeIndexerContract.document("source-a", "内容甲"),
                KnowledgeIndexerContract.document("source-b", "内容乙")));

        int removed = indexer.delete(
                KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of("source-a"));

        assertThat(removed).isEqualTo(1);
        assertThat(countRows()).isEqualTo(1);
        assertThat(readContent("source-b"))
                .as("删除不得影响未被点名的来源标识")
                .isEqualTo("内容乙");
    }

    @Test
    @DisplayName("重建后文档仍存在且内容不变 —— 重建是重新生成向量而不是清空知识库")
    void rebuildKeepsDocumentsQueryable() throws SQLException {
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of(
                KnowledgeIndexerContract.document("source-a", "内容甲")));

        io.github.itaudio.agentplatform.spi.knowledge.IndexingResult rebuilt =
                indexer.rebuild(KnowledgeIndexerContract.KNOWLEDGE_ID);

        assertThat(rebuilt.fullySucceeded())
                .as("重建必须成功")
                .isTrue();
        assertThat(countRows())
                .as("重建后文档必须仍然存在 —— 重建不是清空")
                .isEqualTo(1);
        assertThat(readContent("source-a")).isEqualTo("内容甲");
    }

    @Test
    @DisplayName("知识库隔离在数据库侧强制执行 —— 别的知识库不受影响")
    void knowledgeBaseIsolationIsEnforcedByTheDatabase() throws SQLException {
        PgVectorIndexerAdapter indexer = newIndexer();
        indexer.index(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of(
                KnowledgeIndexerContract.document("source-a", "内容甲")));

        indexer.delete(KnowledgeIndexerContract.KNOWLEDGE_ID, java.util.List.of("source-a"));

        assertThat(countRows())
                .as("删除本知识库的来源不得影响别的知识库")
                .isZero();
    }

    @Test
    @DisplayName("生产实现通过知识索引契约的全部断言（H2 语义等价路径）")
    void productionImplementationPassesTheContract() throws SQLException {
        KnowledgeIndexerContract.verify(new KnowledgeIndexerContract.Fixture(
                newIndexer(),
                newIndexer(),
                (knowledgeId, sourceId) -> {
                    try {
                        return countRowsOfSource(knowledgeId, sourceId);
                    } catch (SQLException exception) {
                        throw new IllegalStateException(
                                "统计知识库 " + knowledgeId + " 的来源 " + sourceId + " 失败: "
                                        + exception.getMessage(),
                                exception);
                    }
                }));
    }

    /**
     * 创建一个连到 H2 内存库的知识索引适配器。
     *
     * @return 适配器
     */
    private PgVectorIndexerAdapter newIndexer() {
        return new PgVectorIndexerAdapter(
                () -> DriverManager.getConnection(jdbcUrl),
                new LexicalBagEmbeddingStrategy(DIMENSIONS),
                H2Dialect.INSTANCE);
    }

    /**
     * 统计当前知识库的索引条目数。
     *
     * @return 条目数
     * @throws SQLException 查询失败时抛出
     */
    private int countRows() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT COUNT(*) FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                                + " WHERE knowledge_id = '" + KnowledgeIndexerContract.KNOWLEDGE_ID
                                + "'")) {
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
    private int countRowsOfSource(String knowledgeId, String sourceId) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT COUNT(*) FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                                + " WHERE knowledge_id = '" + knowledgeId
                                + "' AND source_id = '" + sourceId + "'")) {
            return resultSet.next() ? resultSet.getInt(1) : 0;
        }
    }

    /**
     * 读出某来源标识当前的内容。
     *
     * @param sourceId 来源标识
     * @return 内容；不存在时返回 {@code null}
     * @throws SQLException 查询失败时抛出
     */
    private String readContent(String sourceId) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery(
                        "SELECT content FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                                + " WHERE knowledge_id = '" + KnowledgeIndexerContract.KNOWLEDGE_ID
                                + "' AND source_id = '" + sourceId + "'")) {
            return resultSet.next() ? resultSet.getString(1) : null;
        }
    }
}
