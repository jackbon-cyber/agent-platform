package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.adapter.vector.PgVectorDialect;
import io.github.itaudio.agentplatform.adapter.vector.VectorSqlDialect;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PostgreSQL + pgvector 知识检索适配器 —— 知识检索端口的<b>生产实现</b>。
 *
 * <p><b>为什么在 adapter 层</b>：JDBC、SQL、pgvector 都是<b>具体技术栈</b>。
 * 技术栈实现归 adapter，core 只承载平台语义 —— 依赖方向是 core ← adapter，单向。
 *
 * <p><b>为什么与长期记忆表分开建表</b>：
 * 长期记忆按「作用域」（租户 + 归属主体）隔离，作用域由存储层强制附加；
 * 知识文档按「知识库」隔离 —— 检索端口的入参就是知识库标识，
 * 它的调用方是知识服务，<b>不存在作用域这层概念</b>。
 * 两张表的隔离维度不同，合并成一张会让检索侧被迫带上它根本没有的信息。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 维度取自注入的嵌入策略（{@link EmbeddingStrategy#dimensions()}），
 * 而不是另填一个数字 ——
 * 谎报会让装配期的维度校验通过，却与运行期实际写入的向量不一致。
 *
 * <p><b>检索范围的隔离维度是知识库</b>：
 * 每一条检索 SQL 都带 {@code WHERE knowledge_id = ?}，
 * 知识库之间互不可见 —— 这是契约的硬要求，
 * 不是「记得加个 where」，而是「所有检索都经同一组方法」。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PgVectorRetrieverAdapter implements KnowledgeRetrieverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_RETRIEVER_PGVECTOR;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeRetrieverPort.PORT_ID;

    /** 表名。 */
    public static final String TABLE_NAME = "agent_platform_knowledge_document";

    /**
     * 迁移脚本声明的向量维度 —— {@code vector(1536)}。
     *
     * <p><b>为什么与记忆表用同一个常量值却不共用常量</b>：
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
     * SQL 方言 —— 表结构与检索算子的来源。
     *
     * <p><b>默认是 pgvector</b>：生产环境用的就是它。
     * 另建方言是为了让同一套检索语义能在另一个真实 SQL 引擎上被完整执行。
     */
    private final VectorSqlDialect dialect;

    /**
     * 创建 pgvector 知识检索适配器。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param embeddingStrategy   嵌入策略；不可为 {@code null}，
     *                            且其维度须与迁移脚本声明一致
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PgVectorRetrieverAdapter(
            ConnectionProvider connectionProvider,
            EmbeddingStrategy embeddingStrategy) {
        this(connectionProvider, embeddingStrategy, null);
    }

    /**
     * 创建 pgvector 知识检索适配器 —— 显式指定 SQL 方言。
     *
     * <p>生产方言是 pgvector：传 {@code null} 即采用生产方言。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param embeddingStrategy   嵌入策略；不可为 {@code null}
     * @param dialect             SQL 方言；{@code null} 表示采用生产方言
     * @throws IllegalArgumentException 参数非法时抛出
     */
    PgVectorRetrieverAdapter(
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
                            + "。改维度须同时改迁移脚本与 PgVectorRetrieverAdapter.MIGRATION_VECTOR_DIMENSIONS");
        }
        this.connectionProvider = connectionProvider;
        this.embeddingStrategy = embeddingStrategy;
        this.dialect = dialect == null ? PgVectorDialect.INSTANCE : dialect;
    }

    @Override
    public List<RetrievalHit> retrieve(RetrievalQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("检索查询不能为空");
        }
        if (query.mode() == RetrievalMode.FILTERED) {
            // 结构化过滤需要按元数据字段精确匹配 ——
            // 本实现不提供该能力，必须<b>明确失败</b>而不是静默按向量检索，
            // 否则调用方会以为拿到了过滤结果。
            throw new KnowledgeRetrieverException(
                    "知识检索实现 " + IMPLEMENTATION_ID + " 不支持结构化过滤检索模式"
                            + "（知识库 " + query.knowledgeId() + "）");
        }
        // 距离表达式里的绑定参数必须显式转成 vector（`?::vector`），
        // 否则数据库报 `operator does not exist: vector <=> real[]`。
        String distance = dialect.cosineDistance(
                "embedding", dialect.vectorDistanceParameterCast("?"));
        String presence = dialect.vectorPresencePredicate("embedding", "?");
        String sql = "SELECT source_id, content, " + distance + " AS distance"
                + " FROM " + TABLE_NAME
                + " WHERE knowledge_id = ?"
                + " AND " + presence
                + " ORDER BY distance"
                + " LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setArray(1, embeddingArray(connection, query.text()));
            statement.setString(2, query.knowledgeId());
            int nextParameterIndex = 3;
            if (dialect.vectorPresencePredicateConsumesParameter()) {
                statement.setArray(nextParameterIndex, embeddingArray(connection, query.text()));
                nextParameterIndex++;
            }
            statement.setInt(nextParameterIndex, query.topK());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<RetrievalHit> hits = new ArrayList<>();
                while (resultSet.next()) {
                    hits.add(readHit(resultSet));
                }
                return List.copyOf(hits);
            }
        } catch (SQLException exception) {
            throw new KnowledgeRetrieverException(
                    "知识库 " + query.knowledgeId() + " 检索失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(PortCapability.VECTOR_DIMENSION,
                Integer.toString(embeddingStrategy.dimensions()));
        attributes.put(SUPPORTS_HYBRID, "true");
        attributes.put(SUPPORTS_FILTERED, "false");
        attributes.put(DEGRADED, "false");
        return new PortCapability(attributes);
    }

    /**
     * 索引一批文档到 pgvector。
     *
     * <p><b>为什么写入方法在本类而不是索引端口的实现里</b>：
     * 索引端口（{@code KnowledgeIndexerPort}）与检索端口是<b>两个</b>端口 ——
     * 读多写少与写多可离线落在不同技术栈上。
     * 但当两者落在<b>同一个库</b>（本实现）时，
     * 写入路径与检索路径必须共用同一张表与同一套嵌入策略 ——
     * 否则「写进去的向量检索不到」，
     * 而这个错误不会在写入时暴露，只会在检索时表现为「查出来全是噪声」。
     *
     * <p><b>重复来源标识执行更新而非新增</b>：
     * 主键是 {@code (knowledge_id, source_id)}，重复摄取走 upsert。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param documents   待索引的文档；不可为空
     * @return 实际写入的条数
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeRetrieverException 写入失败时抛出（错误须可定位）
     */
    public int index(String knowledgeId, List<KnowledgeDocument> documents) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("待索引的文档不可为空");
        }
        String sql = "INSERT INTO " + TABLE_NAME
                + " (source_id, knowledge_id, content, embedding)"
                + " VALUES (?, ?, ?, ?)"
                + " ON CONFLICT (knowledge_id, source_id)"
                + " DO UPDATE SET content = EXCLUDED.content, embedding = EXCLUDED.embedding";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            for (KnowledgeDocument document : documents) {
                statement.setString(1, document.sourceId());
                statement.setString(2, knowledgeId);
                statement.setString(3, document.content());
                statement.setArray(4, embeddingArray(connection, document.content()));
                statement.addBatch();
            }
            return statement.executeBatch().length;
        } catch (SQLException exception) {
            throw new KnowledgeRetrieverException(
                    "知识库 " + knowledgeId + " 索引失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 删除指定知识库中的来源标识。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param sourceIds   待删除的来源标识；不可为空
     * @return 实际删除的条数
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeRetrieverException 删除失败时抛出
     */
    public int delete(String knowledgeId, List<String> sourceIds) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (sourceIds == null || sourceIds.isEmpty()) {
            throw new IllegalArgumentException("待删除的来源标识不可为空");
        }
        String placeholders = String.join(", ", java.util.Collections.nCopies(sourceIds.size(), "?"));
        String sql = "DELETE FROM " + TABLE_NAME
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
            throw new KnowledgeRetrieverException(
                    "知识库 " + knowledgeId + " 删除失败: " + exception.getMessage(), exception);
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
     * 从结果集读出一条命中。
     *
     * <p><b>分数取距离的补值</b>：
     * pgvector 的余弦距离取值区间是 {@code [0, 2]}，
     * 越小越相似；而检索命中的分数约定是<b>越大越相似</b>。
     * 因此取 {@code 1 - distance} 作为分数 ——
     * 直接把距离当分数会让排序<b>整个反过来</b>，
     * 而「最相关的排在最前」恰恰是契约的核心要求。
     *
     * @param resultSet 结果集
     * @return 检索命中
     * @throws SQLException 读取失败时抛出
     */
    private static RetrievalHit readHit(ResultSet resultSet) throws SQLException {
        double distance = resultSet.getDouble("distance");
        return RetrievalHit.of(
                resultSet.getString("source_id"),
                1.0d - distance,
                resultSet.getString("content"));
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
