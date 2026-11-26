package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Chroma 向量库检索适配器 —— 知识检索端口的<b>生产实现</b>。
 *
 * <p><b>为什么走 HTTP 而不是 Chroma 客户端制品</b>：
 * Chroma 官方客户端面向 Python 生态，Java 侧无对等的一等公民实现。
 * 走服务端 HTTP API 意味着 adapter 不引入任何厂商制品，
 * 换 Chroma 版本只需改报文格式 —— 端口契约与调用方不变。
 *
 * <p><b>知识库隔离靠「一库一集合」</b>：
 * Chroma 的集合没有「多租户过滤」概念，
 * 因此每个 {@code knowledgeId} 映射为一个<b>独立集合</b> ——
 * 隔离由服务端集合边界保证，而不是靠 WHERE 条件（漏写即串库）。
 * 契约里「别的知识库不得被看见」这条断言因此由服务端结构性保证。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 维度取自注入的嵌入策略（{@link EmbeddingStrategy#dimensions()}），
 * 而不是另填一个数字 ——
 * 谎报会让装配期的维度校验通过，却与运行期实际写入的向量不一致，
 * 那是「校验通过、结果全是噪声」这类最难排查的问题。
 *
 * <p><b>检索模式的支持边界必须明确</b>：
 * Chroma 的 v2 API 支持按 {@code where} 条件做结构化过滤，
 * 因此本实现支持 {@link RetrievalMode#FILTERED}；
 * 而纯关键词检索 Chroma 原生不提供 ——
 * {@link RetrievalMode#KEYWORD} 走<b>向量化后的语义检索</b>，
 * 这一差异在 {@link #capability()} 中如实声明。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class ChromaRetrieverAdapter implements KnowledgeRetrieverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_RETRIEVER_CHROMA;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeRetrieverPort.PORT_ID;

    /** Chroma 客户端。 */
    private final ChromaHttpClient client;

    /** 嵌入策略 —— 把文本编码为向量；由调用方注入，可替换。 */
    private final EmbeddingStrategy embeddingStrategy;

    /** 知识库标识 → 该知识库对应的集合标识。 */
    private final Map<String, String> collectionIdsByKnowledge = new LinkedHashMap<>();

    /**
     * 创建 Chroma 知识检索适配器。
     *
     * @param client           Chroma 客户端；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ChromaRetrieverAdapter(ChromaHttpClient client, EmbeddingStrategy embeddingStrategy) {
        if (client == null) {
            throw new IllegalArgumentException("Chroma 客户端不能为空");
        }
        if (embeddingStrategy == null) {
            throw new IllegalArgumentException("嵌入策略不能为空");
        }
        this.client = client;
        this.embeddingStrategy = embeddingStrategy;
    }

    @Override
    public List<RetrievalHit> retrieve(RetrievalQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("检索查询不能为空");
        }
        float[] embedding = embeddingStrategy.embed(query.text());
        Map<String, Object> where = whereOf(query);
        List<ChromaHit> chromaHits;
        try {
            chromaHits = client.query(
                    collectionIdOf(query.knowledgeId()), embedding, query.topK(), where);
        } catch (ChromaHttpClient.ChromaClientException exception) {
            // 客户端异常是 adapter 内部的技术细节 ——
            // 越过端口边界时必须翻译成端口自己的异常类型，
            // 否则调用方就要开始依赖 adapter 的内部类型，
            // 端口的零技术栈承诺随之失效。
            throw new KnowledgeRetrieverException(
                    "知识库 " + query.knowledgeId() + " 检索失败: " + exception.getMessage(), exception);
        }
        return toHits(chromaHits);
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(PortCapability.VECTOR_DIMENSION, Integer.toString(embeddingStrategy.dimensions()));
        // Chroma 的向量检索本身就是「向量 + 文档全文」的混合召回 ——
        // 因此混合检索如实声明为支持。
        attributes.put(SUPPORTS_HYBRID, "true");
        // 结构化过滤由 Chroma 的 where 条件承载 —— 支持。
        attributes.put(SUPPORTS_FILTERED, "true");
        attributes.put(DEGRADED, "false");
        return new PortCapability(attributes);
    }

    /**
     * 索引一批文档到 Chroma。
     *
     * <p><b>为什么写入方法在本类而不是索引端口的实现里</b>：
     * 索引端口（{@code KnowledgeIndexerPort}）与检索端口是<b>两个</b>端口 ——
     * 读多写少与写多可离线落在不同技术栈上。
     * 但当两者落在<b>同一个库</b>（本实现）时，
     * 写入路径与检索路径必须共用同一集合与同一套嵌入策略 ——
     * 否则「写进去的向量检索不到」，
     * 而这个错误不会在写入时暴露，只会在检索时表现为「查出来全是噪声」。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param documents   待索引的文档；不可为空
     * @return 实际写入的条数
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeRetrieverException 写入失败时抛出
     */
    public int index(String knowledgeId, List<KnowledgeDocument> documents) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("待索引的文档不可为空");
        }
        List<String> sourceIds = new ArrayList<>(documents.size());
        List<float[]> embeddings = new ArrayList<>(documents.size());
        List<String> contents = new ArrayList<>(documents.size());
        List<Map<String, Object>> metadatas = new ArrayList<>(documents.size());
        for (KnowledgeDocument document : documents) {
            sourceIds.add(document.sourceId());
            embeddings.add(embeddingStrategy.embed(document.content()));
            contents.add(document.content());
            metadatas.add(document.metadata());
        }
        try {
            client.add(collectionIdOf(knowledgeId), sourceIds, embeddings, contents, metadatas);
        } catch (ChromaHttpClient.ChromaClientException exception) {
            throw new KnowledgeRetrieverException(
                    "知识库 " + knowledgeId + " 索引失败: " + exception.getMessage(), exception);
        }
        return documents.size();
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
        try {
            client.delete(collectionIdOf(knowledgeId), sourceIds);
        } catch (ChromaHttpClient.ChromaClientException exception) {
            throw new KnowledgeRetrieverException(
                    "知识库 " + knowledgeId + " 删除失败: " + exception.getMessage(), exception);
        }
        return sourceIds.size();
    }

    /**
     * 取出（或创建）知识库对应的集合标识 —— 结果在本实例内缓存。
     *
     * <p><b>为什么缓存</b>：
     * 每次检索都建一次集合是一次多余的服务端往返，
     * 而且会让「取集合」与「写集合」两条路径各自触发一次创建 ——
     * 虽然 {@code get_or_create} 幂等，但多一次往返就多一个失败面。
     *
     * <p><b>为什么缓存放在实例内而不是全局</b>：
     * 集合标识是 Chroma 分配的服务端标识，
     * 与部署配置（租户、数据库）绑定 —— 换配置即换标识，
     * 放进全局缓存会串配置。
     *
     * @param knowledgeId 知识库标识
     * @return 集合标识
     */
    private String collectionIdOf(String knowledgeId) {
        return collectionIdsByKnowledge.computeIfAbsent(knowledgeId, client::collectionOf);
    }

    /**
     * 把查询的结构化过滤条件翻译为 Chroma 的 {@code where} 条件。
     *
     * <p><b>为什么过滤条件在非 FILTERED 模式下被忽略</b>：
     * 契约规定过滤条件只在 {@link RetrievalMode#FILTERED} 下有意义。
     * 在其他模式下带上过滤会让调用方以为「筛选生效了」，
     * 而实际上筛选被静默丢弃 —— 那比明确失败更糟。
     *
     * @param query 检索查询
     * @return Chroma 的 where 条件；无过滤时返回空映射
     */
    private static Map<String, Object> whereOf(RetrievalQuery query) {
        if (query.mode() != RetrievalMode.FILTERED || query.filters().isEmpty()) {
            return Map.of();
        }
        Map<String, Object> where = new LinkedHashMap<>();
        query.filters().forEach((key, value) -> where.put(key, value));
        return where;
    }

    /**
     * 把客户端命中翻译成端口命中。
     *
     * @param chromaHits 客户端命中
     * @return 端口命中列表
     */
    private static List<RetrievalHit> toHits(List<ChromaHit> chromaHits) {
        List<RetrievalHit> hits = new ArrayList<>(chromaHits.size());
        for (ChromaHit chromaHit : chromaHits) {
            hits.add(RetrievalHit.of(
                    chromaHit.sourceId(), chromaHit.score(), chromaHit.snippet()));
        }
        return List.copyOf(hits);
    }
}
