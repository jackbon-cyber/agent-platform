package io.github.itaudio.agentplatform.adapter.knowledge.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalHit;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 内存向量检索适配器 —— 知识检索端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 外部向量库不可用时，服务仍能检索知识，代价是索引不跨进程保留。
 *
 * <p><b>为什么与 {@link LocalLexicalRetrieverAdapter} 并存而不是合并</b>：
 * 两者的检索<b>能力</b>不同，不是同一能力的两个实现：
 * <ul>
 *   <li>本类支持<b>向量与混合</b>模式 —— 用嵌入向量算余弦相似度；</li>
 *   <li>{@code LocalLexicalRetrieverAdapter} 只支持<b>关键词</b>模式，
 *       且<b>不声明</b>向量维度。</li>
 * </ul>
 * 装配期要按「实现声明支持哪些模式」来选实现，
 * 两者的能力声明不同就必须可区分 ——
 * 合并会让「谁负责向量」这件事失去唯一答案。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}，
 * 且<b>不声明</b>向量维度 ——
 * 降级实现用的是词法级近似而非真实语义嵌入，
 * 谎报维度会让装配期的维度校验通过，却与运行期行为相反。
 *
 * <p><b>向量检索的语义质量不达标</b>：
 * 默认嵌入策略是词形计数袋（{@code LexicalBagEmbeddingStrategy}），
 * <b>不是语义嵌入</b> ——
 * 词形不同但语义相同的内容不会相似。
 * 需要真实语义检索时注入真实模型的嵌入策略即可，契约与调用方不变。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemoryRetrieverAdapter implements KnowledgeRetrieverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_RETRIEVER_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeRetrieverPort.PORT_ID;

    /** 嵌入策略 —— 把文本编码为向量；由调用方注入，可替换。 */
    private final EmbeddingStrategy embeddingStrategy;

    /** 知识库标识 → 该知识库下的片段。 */
    private final ConcurrentMap<String, List<RetrievalHit>> hitsByKnowledge = new ConcurrentHashMap<>();

    /**
     * 创建内存向量检索适配器 —— 使用词形计数袋嵌入策略。
     *
     * @param dimensions 向量维度；必须为正整数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public InMemoryRetrieverAdapter(int dimensions) {
        this(new io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy(dimensions));
    }

    /**
     * 创建内存向量检索适配器 —— 显式指定嵌入策略。
     *
     * <p><b>为什么嵌入策略是构造参数</b>：
     * 向量化是「平台 ↔ 外部模型服务」的接缝，不是检索实现的细节。
     * 把它做成参数，接入真实嵌入模型时<b>无需改动本类与契约</b>。
     *
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public InMemoryRetrieverAdapter(EmbeddingStrategy embeddingStrategy) {
        if (embeddingStrategy == null) {
            throw new IllegalArgumentException("嵌入策略不能为空");
        }
        this.embeddingStrategy = embeddingStrategy;
    }

    @Override
    public List<RetrievalHit> retrieve(RetrievalQuery query) {
        if (query == null) {
            throw new IllegalArgumentException("检索查询不能为空");
        }
        if (query.mode() == RetrievalMode.FILTERED) {
            // 结构化过滤在本实现里<b>没有承载物</b> ——
            // 片段的元数据不足以支撑「按字段精确过滤」的语义。
            // 必须<b>明确失败</b>而不是静默按向量检索 ——
            // 静默降级会让调用方以为拿到了过滤结果。
            throw new KnowledgeRetrieverException(
                    "知识检索实现 " + IMPLEMENTATION_ID + " 不支持结构化过滤检索模式"
                            + "（知识库 " + query.knowledgeId() + "）");
        }
        List<RetrievalHit> candidates = hitsByKnowledge.get(query.knowledgeId());
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<RetrievalHit> scored = query.mode() == RetrievalMode.KEYWORD
                ? scoreByKeyword(query, candidates)
                : scoreByVector(query, candidates);
        scored.sort((left, right) -> Double.compare(right.score(), left.score()));
        return List.copyOf(scored.subList(0, Math.min(query.topK(), scored.size())));
    }

    @Override
    public PortCapability capability() {
        // 降级实现<b>不声明</b>向量维度 ——
        // 降级实现的检索结果来自词法级近似，不是真实语义嵌入。
        // 谎报维度会让装配期的维度校验通过，却与运行期行为相反。
        return new PortCapability(Map.of(
                SUPPORTS_HYBRID, "true",
                SUPPORTS_FILTERED, "false",
                DEGRADED, "true"));
    }

    /**
     * 登记一个知识片段 —— 供降级期间仍可被检索到。
     *
     * <p><b>为什么降级实现也需要写入入口</b>：
     * 降级不是「什么都不做」，而是「用弱一点的能力继续服务」。
     * 若降级实现只能读不能写，向量库恢复前新产生的知识就<b>无处安放</b> ——
     * 平台会持续丢知识，而降级反而成了数据损失的原因。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param hit         知识片段；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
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
        hitsByKnowledge.remove(knowledgeId);
    }

    /**
     * 按关键词匹配打分 —— 命中即得分，未命中记零分。
     *
     * @param query      检索查询
     * @param candidates 候选片段
     * @return 带分数的片段列表
     */
    private static List<RetrievalHit> scoreByKeyword(
            RetrievalQuery query, List<RetrievalHit> candidates) {
        String needle = query.text().trim().toLowerCase(java.util.Locale.ROOT);
        List<RetrievalHit> scored = new ArrayList<>(candidates.size());
        for (RetrievalHit candidate : candidates) {
            boolean matched = candidate.snippet().toLowerCase(java.util.Locale.ROOT).contains(needle);
            scored.add(new RetrievalHit(
                    candidate.sourceId(),
                    matched ? 1.0d : 0.0d,
                    candidate.snippet(),
                    candidate.metadata()));
        }
        return scored;
    }

    /**
     * 按向量余弦相似度打分。
     *
     * <p><b>为什么自己算余弦而不是依赖向量库</b>：
     * 降级实现的意义就是<b>不依赖任何外部向量服务</b>；
     * 把相似度算子借给向量库，降级就名存实亡了。
     *
     * @param query      检索查询
     * @param candidates 候选片段
     * @return 带分数的片段列表
     */
    private List<RetrievalHit> scoreByVector(
            RetrievalQuery query, List<RetrievalHit> candidates) {
        float[] queryVector = embeddingStrategy.embed(query.text());
        List<RetrievalHit> scored = new ArrayList<>(candidates.size());
        for (RetrievalHit candidate : candidates) {
            float[] candidateVector = embeddingStrategy.embed(candidate.snippet());
            scored.add(new RetrievalHit(
                    candidate.sourceId(),
                    cosineSimilarity(queryVector, candidateVector),
                    candidate.snippet(),
                    candidate.metadata()));
        }
        return scored;
    }

    /**
     * 计算两个向量的余弦相似度。
     *
     * <p><b>零向量的处理</b>：模长为零时相似度记零 ——
     * 除零会得到 {@code NaN}，而 {@code NaN} 参与排序会让结果<b>不可预测</b>
     * （{@code Double.compare} 对 {@code NaN} 的处理是把它排在最后，
     * 但不同实现的排序稳定性不同，契约「按降序」就变得不可靠）。
     *
     * @param left  左向量
     * @param right 右向量
     * @return 相似度，取值区间 [-1, 1]
     */
    private static double cosineSimilarity(float[] left, float[] right) {
        if (left.length != right.length) {
            throw new IllegalStateException(
                    "向量维度不一致：左 " + left.length + "，右 " + right.length);
        }
        double dotProduct = 0.0d;
        double leftNorm = 0.0d;
        double rightNorm = 0.0d;
        for (int index = 0; index < left.length; index++) {
            dotProduct += (double) left[index] * right[index];
            leftNorm += (double) left[index] * left[index];
            rightNorm += (double) right[index] * right[index];
        }
        if (leftNorm == 0.0d || rightNorm == 0.0d) {
            return 0.0d;
        }
        return dotProduct / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }
}
