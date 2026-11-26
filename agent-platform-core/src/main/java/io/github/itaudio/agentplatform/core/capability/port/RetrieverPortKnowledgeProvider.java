package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 知识检索端口 → 知识检索后端的<b>契约桥接</b>。
 *
 * <p><b>为什么需要桥接</b>（design D5 的分工）：
 * {@link KnowledgeRetrieverPort} 是<b>向量 / 结构化检索</b>能力，
 * {@link KnowledgeProvider} 是<b>业务级文档供给</b>契约。
 * 二者不是同一抽象的两种叫法，因此不合并、不重命名；
 * 但能力侧（{@code RagCapability}）消费的是后者，
 * 端口侧解析出的是前者 —— 中间这道缝必须有人接上，
 * 否则「部署配置选了 pgvector，能力侧却还在用本地词形检索」，
 * 配置写了也不生效。
 *
 * <p><b>桥接的语义取舍</b>：
 * <ul>
 *   <li>{@code retrieve} —— 端口的检索按<b>混合模式</b>发起，
 *       命中转成文档；分数与元数据随文档一起流转，
 *       使「相关度」在桥接后仍然可见。</li>
 *   <li>{@code ingest} —— 端口<b>不提供</b>入库能力
 *       （{@code KnowledgeRetrieverPort} 只有检索）。
 *       桥接因此<b>明确拒绝</b>入库，而不是悄悄丢弃 ——
 *       静默丢弃会让用户以为数据存进去了。</li>
 *   <li>{@code ingestedSourceIds} —— 端口不维护来源集合，
 *       返回空集合并说明原因。</li>
 * </ul>
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的知识契约。
 */
public final class RetrieverPortKnowledgeProvider implements KnowledgeProvider {

    /** 桥接后端标识前缀 —— 用于在能力侧标识「这个后端来自端口」。 */
    public static final String BRIDGED_BACKEND_ID_PREFIX = "port:";

    /** 被桥接的端口实现。 */
    private final KnowledgeRetrieverPort delegate;

    /** 桥接后端标识 —— 端口实现标识。 */
    private final String backendId;

    /**
     * 以端口实现构造桥接后端。
     *
     * @param delegate 端口实现；不可为 {@code null}
     * @param backendId 后端标识（通常为端口实现标识）；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetrieverPortKnowledgeProvider(KnowledgeRetrieverPort delegate, String backendId) {
        if (delegate == null) {
            throw new IllegalArgumentException("被桥接的知识检索端口实现不能为空");
        }
        if (backendId == null || backendId.isBlank()) {
            throw new IllegalArgumentException("桥接后端标识不能为空");
        }
        this.delegate = delegate;
        this.backendId = backendId;
    }

    @Override
    public String id() {
        return BRIDGED_BACKEND_ID_PREFIX + backendId;
    }

    @Override
    public boolean available() {
        // 端口实现的可用性由装配期的端口解析负责（供给失败即降级），
        // 桥接不重复判定 —— 重复判定会让「装配期判定可用、运行期判定不可用」
        // 这种自相矛盾的状态出现。
        return true;
    }

    @Override
    public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
        throw new KnowledgeProvider.KnowledgeProviderException(
                "知识检索端口 " + backendId + " 不提供入库能力"
                        + "（端口契约只有检索）；请改用支持入库的知识后端");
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
        // 桥接统一以混合模式发起：能力侧不感知端口支持的检索模式子集，
        // 由端口实现自己决定降级到何种模式 —— 模式判断属于端口的职责。
        RetrievalQuery retrievalQuery =
                RetrievalQuery.of(knowledgeId, query, topK, RetrievalMode.HYBRID);
        List<RetrievalHit> hits = delegate.retrieve(retrievalQuery);
        return toDocuments(knowledgeId, hits);
    }

    @Override
    public Set<String> ingestedSourceIds(String knowledgeId) {
        // 端口不维护来源集合；返回空集合而非编造 ——
        // 编造会让调用方以为「这些来源都已入库」，进而漏判重复入库。
        return Set.of();
    }

    /**
     * 把端口命中转成能力侧文档。
     *
     * @param knowledgeId 知识库标识
     * @param hits        端口命中列表；可为 {@code null}
     * @return 文档列表，按相关度降序（端口已按相关度降序返回，此处保持次序）
     */
    private static List<KnowledgeDocument> toDocuments(String knowledgeId, List<RetrievalHit> hits) {
        List<KnowledgeDocument> documents = new ArrayList<>();
        if (hits == null || hits.isEmpty()) {
            return documents;
        }
        for (RetrievalHit hit : hits) {
            if (hit == null) {
                continue;
            }
            documents.add(toDocument(knowledgeId, hit));
        }
        return documents;
    }

    /**
     * 把单条端口命中转成能力侧文档。
     *
     * <p><b>为什么把分数写进元数据</b>：
     * 能力侧按相关度排序文档，若分数在此处丢失，
     * 桥接就抹掉了端口的排序语义 ——
     * 而「相关度」正是向量检索相对关键词检索的核心价值。
     *
     * @param knowledgeId 知识库标识
     * @param hit         端口命中
     * @return 文档
     */
    private static KnowledgeDocument toDocument(String knowledgeId, RetrievalHit hit) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(KnowledgeDocument.KNOWLEDGE_ID_METADATA_KEY, knowledgeId);
        metadata.put(METADATA_SCORE, hit.score());
        metadata.putAll(hit.metadata());
        return new KnowledgeDocument(hit.sourceId(), hit.snippet(), metadata);
    }

    /** 元数据键名 —— 承载相关度分数。 */
    public static final String METADATA_SCORE = "score";
}
