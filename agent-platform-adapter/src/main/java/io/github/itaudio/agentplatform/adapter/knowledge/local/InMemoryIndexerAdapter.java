package io.github.itaudio.agentplatform.adapter.knowledge.local;

import io.github.itaudio.agentplatform.spi.knowledge.IndexingResult;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeIndexerPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 内存态知识索引适配器 —— 知识索引端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 外部向量库不可用时，服务仍能接收知识写入，
 * 代价是索引不跨进程保留。
 *
 * <p><b>为什么降级实现也必须能写入</b>：
 * 降级不是「什么都不做」，而是「用弱一点的能力继续服务」。
 * 若降级实现只能读不能写，向量库恢复前新产生的知识就<b>无处安放</b> ——
 * 平台会持续丢知识，而降级反而成了数据损失的原因。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}，
 * 且<b>不声明</b>向量维度 ——
 * 降级实现用的是词法级近似而非真实语义嵌入，
 * 谎报维度会让装配期的维度校验通过，却与运行期行为相反。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemoryIndexerAdapter implements KnowledgeIndexerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.KNOWLEDGE_INDEXER_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = KnowledgeIndexerPort.PORT_ID;

    /** 知识库标识 → 来源标识 → 文档。 */
    private final ConcurrentMap<String, ConcurrentMap<String, KnowledgeDocument>> documentsByKnowledge =
            new ConcurrentHashMap<>();

    @Override
    public IndexingResult index(String knowledgeId, List<KnowledgeDocument> documents) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (documents == null || documents.isEmpty()) {
            throw new IllegalArgumentException("待索引的文档不可为空");
        }
        ConcurrentMap<String, KnowledgeDocument> target =
                documentsByKnowledge.computeIfAbsent(knowledgeId, ignored -> new ConcurrentHashMap<>());
        List<IndexingResult.IndexingFailure> failures = new ArrayList<>();
        int succeeded = 0;
        for (KnowledgeDocument document : documents) {
            if (document == null) {
                failures.add(new IndexingResult.IndexingFailure("unknown", "待索引的文档不可为空"));
                continue;
            }
            try {
                target.put(document.sourceId(), document);
                succeeded++;
            } catch (RuntimeException exception) {
                // 单条失败不得中断整批 —— 失败明细让「哪几条没进去」成为确定事实。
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
        ConcurrentMap<String, KnowledgeDocument> target = documentsByKnowledge.get(knowledgeId);
        if (target == null) {
            return 0;
        }
        int removed = 0;
        for (String sourceId : sourceIds) {
            if (target.remove(sourceId) != null) {
                removed++;
            }
        }
        return removed;
    }

    @Override
    public IndexingResult rebuild(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        ConcurrentMap<String, KnowledgeDocument> target = documentsByKnowledge.get(knowledgeId);
        if (target == null) {
            return new IndexingResult(0, List.of());
        }
        // 重建 = 把已有文档重新走一遍索引路径 ——
        // 内存实现不持有向量，因此「重新生成」等价于「原地覆盖」，
        // 语义与生产实现一致（同一来源标识仍只对应一份生效文档）。
        return index(knowledgeId, List.copyOf(target.values()));
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(SUPPORTS_INCREMENTAL, "true");
        // 降级实现<b>不声明</b>向量维度 ——
        // 降级实现用的是词法级近似而非真实语义嵌入。
        // 谎报维度会让装配期的维度校验通过，却与运行期行为相反。
        attributes.put(DEGRADED, "true");
        return new PortCapability(attributes);
    }

    /**
     * 返回指定知识库当前生效的来源标识集合。
     *
     * <p><b>为什么降级实现也提供这个出口</b>：
     * 调用方需要能回答「这条知识到底进没进索引」——
     * 降级期间尤其重要，因为降级实现不持久化，
     * 重启后这份集合会消失，调用方据此能识别「索引已丢失」。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 来源标识集合；知识库不存在时返回空集合
     */
    public java.util.Set<String> indexedSourceIds(String knowledgeId) {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        ConcurrentMap<String, KnowledgeDocument> target = documentsByKnowledge.get(knowledgeId);
        if (target == null) {
            return java.util.Set.of();
        }
        return java.util.Set.copyOf(target.keySet());
    }

    /**
     * 清空指定知识库的全部索引。
     *
     * @param knowledgeId 知识库标识；不可为空白
     */
    public void clear(String knowledgeId) {
        documentsByKnowledge.remove(knowledgeId);
    }
}
