package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import io.github.itaudio.agentplatform.adapter.vector.PgVectorDialect;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spi.knowledge.IndexingResult;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL + pgvector 知识索引适配器 —— 知识索引端口的<b>生产实现</b>。
 *
 * <p><b>为什么与检索实现分属两个类而共享同一张表</b>：
 * 检索端口与索引端口是<b>两个</b>端口 —— 读多写少与写多可离线
 * 落在不同技术栈上。但当两者落在<b>同一个库</b>（本实现）时，
 * 写入路径与检索路径必须共用同一张表与同一套嵌入策略 ——
 * 否则「写进去的向量检索不到」，
 * 而这个错误不会在写入时暴露，只会在检索时表现为「查出来全是噪声」。
 * 因此本类与 {@link PgVectorRetrieverAdapter} 共享
 * {@link PgVectorRetrieverAdapter#TABLE_NAME} 与同一份嵌入维度常量，
 * 但<b>不共享实现类</b> —— 端口契约不同，实现职责也不同。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 维度取自注入的嵌入策略（{@link EmbeddingStrategy#dimensions()}），
 * 而不是另填一个数字 ——
 * 谎报会让装配期的维度校验通过，却与运行期实际写入的向量不一致。
 *
 * <p><b>失败必须逐条报告，不得静默跳过</b>：
 * 批量摄取时某条文档失败，整批回滚会让已成功的文档全部白做，
 * 而静默跳过会让「索引里有这条文档」变成不确定的事实。
 * 因此本实现<b>逐条</b>提交：每条文档单独一个事务单元，
 * 失败的那条记入失败明细并继续处理其余文档 ——
 * 「哪些文档没进去」因此是<b>确定的事实</b>，而不是一个疑问。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PgVectorIndexerAdapter implements KnowledgeIndexerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_INDEXER_PGVECTOR;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeIndexerPort.PORT_ID;

    /**
     * 迁移脚本声明的向量维度 —— {@code vector(1536)}。
     *
     * <p><b>为什么与检索实现用同一个常量值却不共用常量</b>：
     * 两张表各自独立演进 —— 知识库换嵌入模型时，
     * 不应被迫把长期记忆表的维度一起改。
     * 共用一个常量会让「改一处」变成「改两处」，
     * 而漏改的那一处会以数据库侧措辞难懂的维度报错暴露。
     */
    public static final int MIGRATION_VECTOR_DIMENSIONS = 1536;

    /** 连接工厂 —— 由调用方提供（可能是连接池，也可能是直连）。 */
    private final ConnectionProvider connectionProvider;

    /** 嵌入策略 —— 把文本编码为向量；由调用方注入，可替换。 */
    private final EmbeddingStrategy embeddingStrategy;

    /**
     * SQL 方言 —— 表结构与写入算子的来源。
     *
     * <p><b>默认是 pgvector</b>：生产环境用的就是它。
     */
    private final VectorSqlDialect dialect;

    /**
     * 创建 pgvector 知识索引适配器。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param embeddingStrategy   嵌入策略；不可为 {@code null}，
     *                            且其维度须与迁移脚本声明一致
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorIndexerAdapter(
            ConnectionProvider connectionProvider,
            EmbeddingStrategy embeddingStrategy) {
        this(connectionProvider, embeddingStrategy, null);
    }

    /**
     * 创建 pgvector 知识索引适配器 —— 显式指定 SQL 方言。
     *
     * <p><b>为什么方言是构造参数</b>：
     * 索引写入的 SQL 涉及 upsert 语法与数组元素类型名，
     * 两者都<b>因数据库而异</b>。
     * 把方言做成参数，同一套「重复写入即更新」的语义
     * 就能在另一个真实 SQL 引擎（H2 的 PostgreSQL 兼容模式）上被完整执行 ——
     * 而不必等 pgvector 环境可用时才第一次被执行。
     *
     * <p>生产方言是 pgvector：传 {@code null} 即采用生产方言。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param embeddingStrategy   嵌入策略；不可为 {@code null}
     * @param dialect             SQL 方言；{@code null} 表示采用生产方言
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorIndexerAdapter(
            ConnectionProvider connectionProvider,
            EmbeddingStrategy embeddingStrategy,
            VectorSqlDialect dialect) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (embeddingStrategy == null) {
            throw new IllegalArgumentException("嵌入策略不能为空");
        }
        if (embeddingStrategy.dimensions() != MIGRATION_VECTOR_DIMENSIONS) {
            // 维度与迁移脚本声明不一致 —— 装配期就报错，不等第一次写库失败才暴露。
            throw new IllegalArgumentException(
                    "嵌入策略的维度与迁移脚本声明不一致：迁移脚本 V2__agent_platform_knowledge.sql "
                            + "把 embedding 列声明为 vector(" + MIGRATION_VECTOR_DIMENSIONS + ")，"
                            + "当前嵌入策略声明的维度为 " + embeddingStrategy.dimensions()
                            + "。改维度须同时改迁移脚本与 PgVectorIndexerAdapter.MIGRATION_VECTOR_DIMENSIONS");
        }
        this.connectionProvider = connectionProvider;
        this.embeddingStrategy = embeddingStrategy;
        this.dialect = dialect == null ? PgVectorDialect.INSTANCE : dialect;
    }

    @Override
    public IndexingResult index(String knowledgeId, List<KnowledgeDocument> documents) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("待索引的文档不可为空");
        }
        List<IndexingResult.IndexingFailure> failures = new ArrayList<>();
        int succeeded = 0;
        for (KnowledgeDocument document : documents) {
            if (document == null) {
                failures.add(new IndexingResult.IndexingFailure("unknown", "待索引的文档不可为空"));
                continue;
            }
            try {
                upsert(knowledgeId, document);
                succeeded++;
            } catch (KnowledgeIndexerPort.KnowledgeIndexerException exception) {
                failures.add(new IndexingResult.IndexingFailure(
                        document.sourceId(), exception.getMessage()));
            }
        }
        return new IndexingResult(succeeded, failures);
    }

    @Override
    public int delete(String knowledgeId, List<String> sourceIds) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (sourceIds == null || sourceIds.isEmpty()) {
            throw new IllegalArgumentException("待删除的来源标识不可为空");
        }
        String placeholders = String.join(", ", java.util.Collections.nCopies(sourceIds.size(), "?"));
        String sql = "DELETE FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                + " WHERE knowledge_id = ? AND source_id IN (" + placeholders + ")";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, knowledgeId);
            int index = 2;
            for (String sourceId : sourceIds) {
                statement.setString(index++, sourceId);
            }
            return statement.executeUpdate();
        } catch (SQLException exception) {
            throw new KnowledgeIndexerPort.KnowledgeIndexerException(
                    "知识库 " + knowledgeId + " 删除失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 重建指定知识库的全部索引 —— 用当前嵌入模型<b>重新生成</b>全部向量。
     *
     * <p><b>为什么是「重新生成向量」而不是「清空」</b>：
     * 重建的真实动机是「换嵌入模型 / 换向量维度 / 修复损坏索引」——
     * 这些场景下文档本身没变，变的是它的向量。
     * 若重建只是清空，知识库就变成空的 ——
     * 那不是重建，是清库，而清库之后的内容得从上游重新灌，
     * 「重建」这个操作就不再自足了。
     *
     * <p><b>为什么重建前不删除</b>：
     * 本实现逐条 upsert —— 新向量覆盖旧向量，
     * 中间不存在「该来源在库里不存在」的窗口。
     * 若先删后写，重建期间到达的检索会漏掉这些文档。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 重建结果摘要（成功条数与失败明细）
     * @throws KnowledgeIndexerPort.KnowledgeIndexerException 重建失败时抛出
     */
    @Override
    public IndexingResult rebuild(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        List<KnowledgeDocument> existing = readDocuments(knowledgeId);
        return index(knowledgeId, existing);
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(PortCapability.VECTOR_DIMENSION,
                Integer.toString(embeddingStrategy.dimensions()));
        attributes.put(SUPPORTS_INCREMENTAL, "true");
        attributes.put(DEGRADED, "false");
        return new PortCapability(attributes);
    }

    /**
     * 写入或更新一篇文档 —— 同一来源标识执行更新而非新增副本。
     *
     * <p><b>为什么用 upsert 而不是 delete + insert</b>：
     * 先删后插存在一个窗口 —— 两者之间该来源在库里<b>不存在</b>，
     * 此刻到达的检索会漏掉这条文档。
     * 单条 upsert 没有这个窗口。
     *
     * @param knowledgeId 知识库标识
     * @param document    待写入文档
     * @throws KnowledgeIndexerPort.KnowledgeIndexerException 写入失败时抛出
     */
    private void upsert(String knowledgeId, KnowledgeDocument document) {
        String sql = dialect.upsertStatement(
                PgVectorRetrieverAdapter.TABLE_NAME,
                "source_id, knowledge_id, content, embedding",
                "?, ?, ?, ?",
                "knowledge_id, source_id",
                "content, embedding");
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, document.sourceId());
            statement.setString(2, knowledgeId);
            statement.setString(3, document.content());
            statement.setArray(4, embeddingArray(connection, document.content()));
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new KnowledgeIndexerPort.KnowledgeIndexerException(
                    "知识库 " + knowledgeId + " 索引文档 " + document.sourceId()
                            + " 失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 构造绑定用的向量数组。
     *
     * @param connection 数据库连接
     * @param content    待编码文本
     * @return 向量数组
     * @throws SQLException 创建数组失败时抛出
     */
    private java.sql.Array embeddingArray(Connection connection, String content) throws SQLException {
        // createArrayOf 需要 Object[] —— float[] 是原始数组，不能直接传。
        float[] vector = embeddingStrategy.embed(content);
        Object[] boxed = new Object[vector.length];
        for (int index = 0; index < vector.length; index++) {
            boxed[index] = vector[index];
        }
        return connection.createArrayOf(dialect.arrayElementTypeName(), boxed);
    }

    /**
     * 读出指定知识库当前已索引的文档 —— 重建的输入。
     *
     * <p><b>为什么重建需要读回原文</b>：
     * 索引表里存着文档内容（{@code content} 列），
     * 因此「重新生成向量」不需要上游重新提供文档 ——
     * 重建因此是<b>自足</b>的运维操作，不依赖内容库是否可达。
     *
     * @param knowledgeId 知识库标识
     * @return 已索引文档列表；知识库不存在时返回空列表
     * @throws KnowledgeIndexerPort.KnowledgeIndexerException 读取失败时抛出
     */
    private List<KnowledgeDocument> readDocuments(String knowledgeId) {
        String sql = "SELECT source_id, content FROM " + PgVectorRetrieverAdapter.TABLE_NAME
                + " WHERE knowledge_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, knowledgeId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<KnowledgeDocument> documents = new ArrayList<>();
                while (resultSet.next()) {
                    Map<String, Object> metadata = new LinkedHashMap<>();
                    metadata.put(KnowledgeDocument.KNOWLEDGE_ID_METADATA_KEY, knowledgeId);
                    documents.add(new KnowledgeDocument(
                            resultSet.getString("source_id"),
                            resultSet.getString("content"),
                            metadata));
                }
                return documents;
            }
        } catch (SQLException exception) {
            throw new KnowledgeIndexerPort.KnowledgeIndexerException(
                    "知识库 " + knowledgeId + " 读取已索引文档失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 连接工厂 —— 把「怎么拿连接」交给调用方。
     *
     * <p>这样本类不绑定任何连接池技术栈，调用方按自己的基础设施注入即可。
     */
    @FunctionalInterface
    public interface ConnectionProvider {

        /**
         * 提供一个数据库连接。
         *
         * @return 数据库连接；调用方负责关闭
         * @throws SQLException 获取连接失败时抛出
         */
        Connection connection() throws SQLException;
    }
}
