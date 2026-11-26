package io.github.itaudio.agentplatform.adapter.knowledge.http;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spec.KnowledgeProviderIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于检索服务 HTTP 接口的知识检索后端。
 *
 * <p><b>内置后端之一</b>（5.4）：与 {@code LocalLexicalKnowledgeProvider}
 * 并列构成「至少两种可切换后端」。两者实现同一份
 * {@link KnowledgeProvider} 契约，
 * 切换后端时<b>同一份智能体定义无需修改</b>。
 *
 * <p><b>可用性判定</b>：{@link #available()} 通过<b>探测端点</b>判断 ——
 * 后端在当前环境不可用时，装配期即失败并指明后端不可用，
 * SHALL NOT 静默回退。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class HttpKnowledgeProvider implements KnowledgeProvider {

    /** 后端标识。 */
    public static final String BACKEND_ID = KnowledgeProviderIds.HTTP_RETRIEVAL;

    /** 检索服务客户端。 */
    private final KnowledgeServiceClient client;

    /** 可用性探测器 —— 判断服务在当前环境是否可用。 */
    private final AvailabilityProbe availabilityProbe;

    /**
     * 创建基于 HTTP 的知识检索后端。
     *
     * @param client           检索服务客户端；不可为 {@code null}
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HttpKnowledgeProvider(
            KnowledgeServiceClient client, AvailabilityProbe availabilityProbe) {
        if (client == null) {
            throw new IllegalArgumentException("检索服务客户端不能为空");
        }
        if (availabilityProbe == null) {
            throw new IllegalArgumentException("可用性探测器不能为空");
        }
        this.client = client;
        this.availabilityProbe = availabilityProbe;
    }

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
        return availabilityProbe.available();
    }

    @Override
    public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (document == null) {
            throw new IllegalArgumentException("待入库文档不能为空");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("source_id", document.sourceId());
        payload.put("content", document.content());
        payload.put("metadata", document.metadata());
        try {
            client.index(knowledgeId, payload);
        } catch (KnowledgeServiceClient.RetrievalClientException exception) {
            // 入库失败 SHALL 返回可定位的错误 ——
            // 消息中指明知识库、来源标识与原因。
            throw new KnowledgeProvider.KnowledgeProviderException(
                    "知识库 " + knowledgeId + " 写入来源 " + document.sourceId() + " 失败: "
                            + exception.getMessage(), exception);
        }
        Map<String, Object> metadata = new LinkedHashMap<>(document.metadata());
        metadata.put(KnowledgeDocument.KNOWLEDGE_ID_METADATA_KEY, knowledgeId);
        return new KnowledgeDocument(document.sourceId(), document.content(), metadata);
    }

    @Override
    public List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("查询文本不能为空");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + topK);
        }
        List<Map<String, Object>> raw;
        try {
            raw = client.search(knowledgeId, query, topK);
        } catch (KnowledgeServiceClient.RetrievalClientException exception) {
            throw new KnowledgeProvider.KnowledgeProviderException(
                    "知识库 " + knowledgeId + " 检索失败: " + exception.getMessage(), exception);
        }
        List<KnowledgeDocument> documents = new ArrayList<>();
        for (Map<String, Object> item : raw) {
            documents.add(toDocument(knowledgeId, item));
        }
        // 条数上限在实现侧生效 —— 服务端未遵守时也不得超出上限。
        return List.copyOf(documents.subList(0, Math.min(topK, documents.size())));
    }

    @Override
    public Set<String> ingestedSourceIds(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        try {
            return Set.copyOf(client.listSourceIds(knowledgeId));
        } catch (KnowledgeServiceClient.RetrievalClientException exception) {
            throw new KnowledgeProvider.KnowledgeProviderException(
                    "知识库 " + knowledgeId + " 列举来源标识失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把服务端返回的文档字段映射转为契约对象。
     *
     * @param knowledgeId 知识库标识
     * @param item        文档字段映射
     * @return 知识文档
     */
    @SuppressWarnings("unchecked")
    private static KnowledgeDocument toDocument(String knowledgeId, Map<String, Object> item) {
        Object sourceId = item.get("source_id");
        Object content = item.get("content");
        Map<String, Object> metadata = new LinkedHashMap<>();
        Object rawMetadata = item.get("metadata");
        if (rawMetadata instanceof Map<?, ?> map) {
            metadata.putAll((Map<String, Object>) map);
        }
        metadata.put(KnowledgeDocument.KNOWLEDGE_ID_METADATA_KEY, knowledgeId);
        return new KnowledgeDocument(
                sourceId == null ? "" : String.valueOf(sourceId),
                content == null ? "" : String.valueOf(content),
                metadata);
    }

    /**
     * 可用性探测器 —— 判断检索服务在当前环境是否可用。
     *
     * <p><b>为什么是独立接口</b>：可用性判定可能是一次轻量的健康检查，
     * 也可能是部署侧已知的静态结论。用窄接口表达，
     * 测试可以注入假探测器而不必起真实服务。
     */
    @FunctionalInterface
    public interface AvailabilityProbe {

        /**
         * 判断服务当前是否可用。
         *
         * @return 可用返回 {@code true}
         */
        boolean available();
    }
}
