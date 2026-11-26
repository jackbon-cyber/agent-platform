package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 知识检索的内存态参考实现 —— 契约语义的承载者（<b>始终</b>执行）。
 *
 * <p><b>为什么放在 SPI</b>：与 {@code InMemoryLongTermStore} /
 * {@code InMemoryEpisodicStore} 同理 —— 契约语义需要一个
 * <b>不依赖任何技术栈</b>的承载者，测试才能在任何环境下真实执行。
 *
 * <p><b>检索语义是词形包含匹配，不是语义检索</b>：
 * 与 {@code LexicalBagEmbeddingStrategy} 同理，本实现<b>不</b>提供语义相似度，
 * 仅用于验证「知识库隔离、条数上限、来源标识可回溯、重复入库可识别」
 * 这些契约语义。接入真实语义检索需替换整个 {@link KnowledgeProvider} 实现。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class InMemoryKnowledgeProvider implements KnowledgeProvider {

    /** 后端标识。 */
    public static final String BACKEND_ID = io.github.itaudio.agentplatform.spec.KnowledgeProviderIds.IN_MEMORY;

    /** 知识库标识 → 来源标识 → 文档。 */
    private final Map<String, Map<String, KnowledgeDocument>> knowledgeBases = new LinkedHashMap<>();

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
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
        // 来源标识必须可回溯到知识库 —— 把它写进元数据，
        // 使「返回的文档均属于该知识库」成为随文档流转的事实。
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
        // 条数上限在<b>实现侧</b>生效 —— 不是调用方自觉截断。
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
