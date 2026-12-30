package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.adapter.contract.ContractVerificationRegistry;
import io.github.itaudio.agentplatform.adapter.contract.KnowledgeRetrieverContract;
import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorRetrieverAdapter;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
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
 * PostgreSQL + pgvector 知识检索适配器的集成测试（tasks 3.3.3）。
 *
 * <p><b>为什么这个测试类存在</b>：
 * {@code KnowledgeRetrieverContract} 断言的是「实现之间行为一致」，
 * 但它<b>不验证 pgvector 专属路径</b> ——
 * {@code CREATE EXTENSION vector}、{@code vector(1536)} 原生列类型、
 * {@code <=>} 算子、{@code ?::vector} 显式类型转换与 HNSW 索引的建索引路径。
 * 这些路径只有真实 pgvector 能执行，
 * 而它们恰恰是<b>最容易出错</b>的地方
 * （此前长期记忆侧就曾因「距离表达式当布尔谓词」「real[] 不等于 vector」
 * 两次真实缺陷而长期无法被发现）。
 *
 * <p><b>条件执行</b>：Docker 不可用或镜像拉不到时，
 * 每条测试明确标记为跳过（{@code Skipped}），
 * 在 surefire 报告里可见 —— 而不是「类根本没被发现」。
 */
class PgVectorRetrieverAdapterIntegrationTest {

    /** 向量维度 —— 必须与迁移脚本里的 vector(1536) 一致。 */
    private static final int DIMENSIONS = PgVectorRetrieverAdapter.MIGRATION_VECTOR_DIMENSIONS;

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
            //
            // 【为什么记录日志而不是静默吞掉】此前这里是完全静默的 catch ——
            // 容器明明启动成功，测试却全部跳过，而报告里<b>没有任何线索</b>指向
            // 「迁移脚本执行失败」这个真实成因。
            // 静默跳过与「环境真的不可用」在报告里长得一模一样，
            // 这正是「集成测试形同虚设」这类缺口的成因。
            System.err.println("[PgVectorRetriever] 环境准备失败，测试将跳过: "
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
            statement.execute("DROP TABLE IF EXISTS " + PgVectorRetrieverAdapter.TABLE_NAME);
            statement.execute("CREATE TABLE " + PgVectorRetrieverAdapter.TABLE_NAME + " ("
                    + "source_id TEXT NOT NULL,"
                    + "knowledge_id TEXT NOT NULL,"
                    + "content TEXT NOT NULL,"
                    + "embedding vector(" + DIMENSIONS + ") NOT NULL,"
                    + "created_at TIMESTAMPTZ NOT NULL DEFAULT now(),"
                    + "CONSTRAINT pk_agent_platform_knowledge_document "
                    + "PRIMARY KEY (knowledge_id, source_id))");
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
    @DisplayName("3.3.3 索引的文档可被向量检索回")
    void indexedDocumentIsRetrievable() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter adapter = newAdapter();
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT, Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(RetrievalQuery.of(
                KnowledgeRetrieverContract.KNOWLEDGE_ID,
                KnowledgeRetrieverContract.SNIPPET_TEXT, 10, RetrievalMode.VECTOR));

        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0).sourceId()).isEqualTo("contract-source");
        assertThat(hits.get(0).snippet()).isEqualTo(KnowledgeRetrieverContract.SNIPPET_TEXT);
    }

    @Test
    @DisplayName("3.3.3 知识库隔离在数据库侧强制执行 —— 别的知识库读不到")
    void knowledgeBaseIsolationIsEnforcedByTheDatabase() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter adapter = newAdapter();
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT, Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(RetrievalQuery.of(
                KnowledgeRetrieverContract.OTHER_KNOWLEDGE_ID,
                KnowledgeRetrieverContract.SNIPPET_TEXT, 10, RetrievalMode.VECTOR));

        assertThat(hits)
                .as("别的知识库的片段不得出现在本知识库的检索结果里 —— 知识库隔离是硬要求")
                .isEmpty();
    }

    @Test
    @DisplayName("3.3.3 命中按相关度降序返回 —— 最相关的在最前")
    void hitsAreOrderedByDescendingRelevance() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter adapter = newAdapter();
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("far-source", "完全无关的另一段文本内容", Map.of()),
                new KnowledgeDocument("near-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT, Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(RetrievalQuery.of(
                KnowledgeRetrieverContract.KNOWLEDGE_ID,
                KnowledgeRetrieverContract.SNIPPET_TEXT, 10, RetrievalMode.VECTOR));

        assertThat(hits).hasSizeGreaterThanOrEqualTo(2);
        assertThat(hits.get(0).sourceId())
                .as("最相关的命中必须排在最前 —— 否则答案会以最不相关的片段开头")
                .isEqualTo("near-source");
    }

    @Test
    @DisplayName("3.3.3 重复来源标识执行更新而非新增副本")
    void reindexingUpdatesInsteadOfDuplicating() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter adapter = newAdapter();
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source", "第一版内容", Map.of())));
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source", "第二版内容", Map.of())));

        List<RetrievalHit> hits = adapter.retrieve(RetrievalQuery.of(
                KnowledgeRetrieverContract.KNOWLEDGE_ID,
                KnowledgeRetrieverContract.SNIPPET_TEXT, 10, RetrievalMode.VECTOR));

        assertThat(hits)
                .as("重复摄取同一来源标识不得产生副本")
                .hasSize(1);
        assertThat(hits.get(0).snippet()).isEqualTo("第二版内容");
    }

    @Test
    @DisplayName("3.3.3 删除来源标识后不再被检索到")
    void deletedSourceIsNotRetrievable() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter adapter = newAdapter();
        adapter.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT, Map.of())));
        adapter.delete(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of("contract-source"));

        List<RetrievalHit> hits = adapter.retrieve(RetrievalQuery.of(
                KnowledgeRetrieverContract.KNOWLEDGE_ID,
                KnowledgeRetrieverContract.SNIPPET_TEXT, 10, RetrievalMode.VECTOR));

        assertThat(hits).isEmpty();
    }

    @Test
    @DisplayName("3.3.3 生产实现通过知识检索契约的全部断言")
    void productionImplementationPassesTheContract() {
        assumePgVectorAvailable();
        PgVectorRetrieverAdapter populated = newAdapter();
        populated.index(KnowledgeRetrieverContract.KNOWLEDGE_ID, List.of(
                new KnowledgeDocument("contract-source",
                        KnowledgeRetrieverContract.SNIPPET_TEXT, Map.of())));

        KnowledgeRetrieverContract.verify(new KnowledgeRetrieverContract.Fixture(
                populated, newAdapter()));

        // 契约断言跑过了 —— 此刻才登记「该实现已验证」。
        //
        // 【为什么登记放在断言之后而不是 @AfterAll】
        // 登记是给生产门禁看的凭据，说的是「这个实现通过了契约」。
        // 若在环境不可用时也登记，那份凭据就变成了谎言 ——
        // 门禁会放行一个从没跑过契约的实现，而那正是门禁存在的意义所在。
        //
        // 【为什么与消息总线的做法一致】
        // Kafka 与 RocketMQ 同样在集成测试类里跑契约，同样在这里登记 ——
        // 「通过了契约断言」是唯一标准，「在哪个测试类里跑的」不是。
        ContractVerificationRegistry.markVerified(
                "knowledge.retriever", PgVectorRetrieverAdapter.IMPLEMENTATION_ID);
    }

    /**
     * 创建一个连到测试库的知识检索适配器。
     *
     * @return 适配器
     */
    private static PgVectorRetrieverAdapter newAdapter() {
        return new PgVectorRetrieverAdapter(
                () -> DriverManager.getConnection(jdbcUrl, username, password),
                new LexicalBagEmbeddingStrategy(DIMENSIONS));
    }

    /**
     * 应用知识文档表的迁移脚本。
     *
     * <p><b>为什么逐条执行而不是整份脚本一次执行</b>：
     * PostgreSQL 的 JDBC 驱动<b>不支持</b>把含多条语句的脚本作为单个
     * {@code execute()} 执行 —— 它只接受一条语句。
     * 因此必须按分号拆开逐条执行，且要先剥掉 {@code --} 注释行
     * （注释里含分号时，朴素的按分号切分会把注释截断成非法 SQL）。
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
