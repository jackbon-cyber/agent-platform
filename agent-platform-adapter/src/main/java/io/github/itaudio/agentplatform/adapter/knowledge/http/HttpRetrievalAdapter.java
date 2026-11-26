package io.github.itaudio.agentplatform.adapter.knowledge.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 检索服务检索适配器 —— 知识检索端口的<b>生产实现</b>。
 *
 * <p><b>为什么复用既有 {@link RetrievalServiceClient} 而不是另写一个客户端</b>：
 * 仓库里已有一套经过验证的检索服务 HTTP 客户端 ——
 * 认证头、错误映射（401/403 → 认证失败、4xx → 请求非法、5xx → 服务端故障）、
 * 条数上限下推都已在那一处收敛。
 * 再写一个客户端只会让<b>两套错误映射</b>并存，
 * 排障时看到的行为会因实现而异。
 * 本类只做一件事：把端口契约的查询与命中，翻译成该客户端认识的形态。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 本实现走的是外部向量服务，其嵌入维度由<b>部署配置</b>决定 ——
 * 构造时必须显式传入，否则装配期无从比对。
 * 谎报维度会让装配期校验通过，却与运行期的实际检索结果不符 ——
 * 那是最难排查的一类问题：校验通过、结果全是噪声。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpRetrievalAdapter implements KnowledgeRetrieverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_RETRIEVER_HTTP;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeRetrieverPort.PORT_ID;

    /** 检索服务客户端 —— HTTP 细节由它收敛。 */
    private final KnowledgeServiceClient client;

    /** 嵌入向量维度 —— 装配期据此比对定义要求。 */
    private final int vectorDimension;

    /**
     * 创建检索服务适配器。
     *
     * @param client          检索服务客户端；不可为 {@code null}
     * @param vectorDimension 嵌入向量维度；必须为正整数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpRetrievalAdapter(KnowledgeServiceClient client, int vectorDimension) {
        if (client == null) {
            throw new IllegalArgumentException("检索服务客户端不能为空");
        }
        if (vectorDimension <= 0) {
            throw new IllegalArgumentException("嵌入向量维度必须为正整数，实际取值: " + vectorDimension);
        }
        this.client = client;
        this.vectorDimension = vectorDimension;
    }

    @Override
    public List<RetrievalHit> retrieve(RetrievalQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("检索查询不能为空");
        }
        if (query.mode() == RetrievalMode.FILTERED) {
            // 结构化过滤由检索服务侧的过滤参数承载 ——
            // 但客户端契约只暴露了「文本检索」一种入口，
            // 因此这里必须<b>明确失败</b>而不是静默按文本检索 ——
            // 静默降级会让调用方以为拿到了过滤结果。
            throw new KnowledgeRetrieverException(
                    "知识检索实现 " + IMPLEMENTATION_ID + " 当前不支持结构化过滤检索模式"
                            + "（知识库 " + query.knowledgeId() + "）");
        }
        List<Map<String, Object>> documents;
        try {
            documents = client.search(query.knowledgeId(), query.text(), query.topK());
        } catch (KnowledgeServiceClient.RetrievalClientException exception) {
            // 客户端异常是 adapter 内部的技术细节 ——
            // 越过端口边界时必须翻译成端口自己的异常类型，
            // 否则调用方就要开始依赖 adapter 的内部类型，
            // 端口的零技术栈承诺随之失效。
            throw new KnowledgeRetrieverException(
                    "知识库 " + query.knowledgeId() + " 检索失败: " + exception.getMessage(), exception);
        }
        return toHits(documents);
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(PortCapability.VECTOR_DIMENSION, Integer.toString(vectorDimension));
        attributes.put(SUPPORTS_HYBRID, "true");
        attributes.put(SUPPORTS_FILTERED, "false");
        attributes.put(DEGRADED, "false");
        return new PortCapability(attributes);
    }

    /**
     * 把服务端的文档字段映射翻译成检索命中。
     *
     * @param documents 文档字段映射列表
     * @return 检索命中列表
     */
    private static List<RetrievalHit> toHits(List<Map<String, Object>> documents) {
        List<RetrievalHit> hits = new ArrayList<>(documents.size());
        for (Map<String, Object> document : documents) {
            Object sourceId = document.get("source_id");
            if (sourceId == null || String.valueOf(sourceId).isBlank()) {
                // 命中必须可溯源 —— 没有来源标识的命中直接丢弃，
                // 而不是放一个空标识进去让下游带着它去回答用户。
                continue;
            }
            Object content = document.get("content");
            Object score = document.get("score");
            hits.add(RetrievalHit.of(
                    String.valueOf(sourceId),
                    score instanceof Number number ? number.doubleValue() : 0.0d,
                    content == null ? "" : String.valueOf(content)));
        }
        return List.copyOf(hits);
    }
}
