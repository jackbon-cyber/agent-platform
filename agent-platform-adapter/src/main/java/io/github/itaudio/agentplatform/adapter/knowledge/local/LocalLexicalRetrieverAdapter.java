package io.github.itaudio.agentplatform.adapter.knowledge.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 本地词法检索适配器 —— 知识检索端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 向量服务不可用时，服务仍能检索知识，代价是只有关键词匹配能力。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}、
 * {@code supportsHybrid = "false"}、{@code supportsFiltered = "false"}，
 * 并且<b>不声明</b>向量维度 ——
 * 它根本没有向量，谎报维度会让装配期的维度校验通过却与运行期行为相反。
 *
 * <p><b>为什么复用既有 {@link LocalLexicalKnowledgeProvider} 的匹配算法</b>：
 * 本仓库已有一套词法匹配实现（大小写不敏感的子串匹配），
 * 本类沿用同一口径，避免两处匹配语义漂移 ——
 * 同一个查询在「文档级 provider」与「检索端口」下应当命中相同的文本。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalLexicalRetrieverAdapter implements KnowledgeRetrieverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_RETRIEVER_LOCAL_LEXICAL;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeRetrieverPort.PORT_ID;

    /** 知识库标识 → 该知识库下的片段。 */
    private final ConcurrentMap<String, List<RetrievalHit>> hitsByKnowledge = new ConcurrentHashMap<>();

    @Override
    public List<RetrievalHit> retrieve(RetrievalQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("检索查询不能为空");
        }
        if (query.mode() == RetrievalMode.VECTOR) {
            // 不支持向量检索时必须<b>明确失败</b>而不是静默返回空列表 ——
            // 空列表与「检索到了但没有命中」无法区分，
            // 调用方会据此误以为「知识库里没有相关内容」，
            // 从而做出错误决策。
            throw new KnowledgeRetrieverException(
                    "知识检索实现 " + IMPLEMENTATION_ID + " 不支持向量检索模式"
                            + "（知识库 " + query.knowledgeId() + "）"
                            + " —— 该实现只提供关键词匹配能力");
        }
        List<RetrievalHit> candidates = hitsByKnowledge.get(query.knowledgeId());
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String normalizedQuery = query.text().trim().toLowerCase(Locale.ROOT);
        List<RetrievalHit> matched = new ArrayList<>();
        for (RetrievalHit candidate : candidates) {
            if (candidate.snippet().toLowerCase(Locale.ROOT).contains(normalizedQuery)) {
                matched.add(candidate);
            }
        }
        matched.sort((left, right) -> Double.compare(right.score(), left.score()));
        return List.copyOf(matched.subList(0, Math.min(query.topK(), matched.size())));
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                SUPPORTS_HYBRID, "false",
                SUPPORTS_FILTERED, "false",
                DEGRADED, "true"));
    }

    /**
     * 登记一个知识片段 —— 供降级期间仍可被检索到。
     *
     * <p><b>为什么降级实现也需要写入入口</b>：
     * 降级不是「什么都不做」，而是「用弱一点的能力继续服务」。
     * 若降级实现只能读不能写，
     * 向量服务恢复前新产生的知识就<b>无处安放</b> ——
     * 平台会持续丢知识，而降级反而成了数据损失的原因。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param hit         知识片段；不可为 {@code null}
     */
    public void put(String knowledgeId, RetrievalHit hit) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (hit == null) {
            throw new IllegalArgumentException("知识片段不能为空");
        }
        hitsByKnowledge.computeIfAbsent(knowledgeId, ignored -> new ArrayList<>()).add(hit);
    }

    /**
     * 清空指定知识库的全部片段。
     *
     * @param knowledgeId 知识库标识；不可为空白
     */
    public void clear(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        hitsByKnowledge.remove(knowledgeId);
    }
}
