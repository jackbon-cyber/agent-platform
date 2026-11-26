package io.github.itaudio.agentplatform.adapter.knowledge.local;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spec.KnowledgeProviderIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 本地词形检索后端 —— 内置的<b>第二种</b>知识检索后端。
 *
 * <p><b>为什么与 SPI 的 {@code InMemoryKnowledgeProvider} 不是同一个东西</b>：
 * SPI 的内存实现是<b>契约语义的承载者</b>（供测试与参考），
 * 本类是<b>内置后端之一</b>—— 它有独立的标识
 * （{@link #BACKEND_ID}）、独立的可用性判定，
 * 与 {@code HttpKnowledgeProvider} 一起构成「至少两种可切换后端」，
 * 供部署侧在没有外部检索服务时选用。
 *
 * <p><b>检索语义是词形包含匹配，不是语义检索</b>：
 * 本后端<b>不</b>提供语义相似度。接入真实语义检索需替换整个
 * {@link KnowledgeProvider} 实现，契约与调用方不变。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalLexicalKnowledgeProvider implements KnowledgeProvider {

    /** 后端标识。 */
    public static final String BACKEND_ID = KnowledgeProviderIds.LOCAL_LEXICAL;

    /** 知识库标识 → 来源标识 → 文档。 */
    private final Map<String, Map<String, KnowledgeDocument>> knowledgeBases = new LinkedHashMap<>();

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
        // 本地后端无外部依赖，恒为可用。
        return true;
    }

    @Override
    public KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (document == null) {
            throw new IllegalArgumentException("待入库文档不能为空");
        }
        String sourceId = document.sourceId();
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("来源标识不能为空");
        }
        Map<String, Object> metadata = new LinkedHashMap<>(document.metadata());
        metadata.put(KnowledgeDocument.KNOWLEDGE_ID_METADATA_KEY, knowledgeId);
        KnowledgeDocument stored = new KnowledgeDocument(sourceId, document.content(), metadata);

        Map<String, KnowledgeDocument> documents =
                knowledgeBases.computeIfAbsent(knowledgeId, ignored -> new LinkedHashMap<>());
        // 同一来源标识重复入库 → 覆盖更新，不新增副本。
        documents.put(sourceId, stored);
        return stored;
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
        Map<String, KnowledgeDocument> documents = knowledgeBases.get(knowledgeId);
        if (documents == null) {
            return List.of();
        }
        List<KnowledgeDocument> hits = new ArrayList<>();
        for (KnowledgeDocument document : documents.values()) {
            if (matches(document, query)) {
                hits.add(document);
            }
        }
        // 条数上限在实现侧生效。
        return List.copyOf(hits.subList(0, Math.min(topK, hits.size())));
    }

    @Override
    public Set<String> ingestedSourceIds(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        Map<String, KnowledgeDocument> documents = knowledgeBases.get(knowledgeId);
        if (documents == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(documents.keySet());
    }

    /**
     * 判断文档是否命中查询词。
     *
     * <p>词形包含匹配：查询词（按空白切分）全部出现在内容中即命中。
     *
     * @param document 文档
     * @param query    查询词
     * @return 命中返回 {@code true}
     */
    private static boolean matches(KnowledgeDocument document, String query) {
        String content = document.content().toLowerCase(Locale.ROOT);
        for (String token : query.toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!token.isBlank() && !content.contains(token)) {
                return false;
            }
        }
        return true;
    }
}
