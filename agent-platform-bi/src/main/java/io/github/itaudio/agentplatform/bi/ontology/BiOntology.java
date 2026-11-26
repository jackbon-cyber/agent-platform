package io.github.itaudio.agentplatform.bi.ontology;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.EntityMapping;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.ValidationIssue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BI 本体快照 —— 加载后的本体定义集合。
 *
 * <p><b>为什么本体是「快照」而不是可变的全局状态</b>：
 * 语义层必须能产出<b>可重现的确定产物</b>（spec：同一份本体连续生成两次结果一致）。
 * 若本体是活的全局状态，两次生成之间的任何改动都会让结果漂移，
 * 「可重现」这条要求就无从验证。
 *
 * @param id             本体标识；不可为空白
 * @param version        本体版本；不可为空白
 * @param subjectDomain  主题域；不可为空白
 * @param metrics        指标定义（按标识索引）；不可为 {@code null}
 * @param dimensions     维度定义（按标识索引）；不可为 {@code null}
 * @param entities       实体映射（按标识索引）；不可为 {@code null}
 * @param sources        定义标识 → 源文件相对路径；不可为 {@code null}
 * @param metricLines    指标标识 → 源文件行号；不可为 {@code null}
 * @param dimensionLines 维度标识 → 源文件行号；不可为 {@code null}
 * @param entityLines    实体标识 → 源文件行号；不可为 {@code null}
 */
public record BiOntology(
        String id,
        String version,
        String subjectDomain,
        Map<String, MetricDefinition> metrics,
        Map<String, DimensionDefinition> dimensions,
        Map<String, EntityMapping> entities,
        Map<String, String> sources,
        Map<String, Integer> metricLines,
        Map<String, Integer> dimensionLines,
        Map<String, Integer> entityLines) {

    /**
     * 规范化构造：校验必填项并冻结映射。
     *
     * @throws IllegalArgumentException 任一必填项缺失时抛出
     */
    public BiOntology {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("本体标识不能为空");
        }
        id = id.trim();
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("本体版本不能为空");
        }
        version = version.trim();
        if (subjectDomain == null || subjectDomain.isBlank()) {
            throw new IllegalArgumentException("本体主题域不能为空");
        }
        subjectDomain = subjectDomain.trim();
        metrics = metrics == null ? Map.of() : Map.copyOf(metrics);
        dimensions = dimensions == null ? Map.of() : Map.copyOf(dimensions);
        entities = entities == null ? Map.of() : Map.copyOf(entities);
        sources = sources == null ? Map.of() : Map.copyOf(sources);
        metricLines = metricLines == null ? Map.of() : Map.copyOf(metricLines);
        dimensionLines = dimensionLines == null ? Map.of() : Map.copyOf(dimensionLines);
        entityLines = entityLines == null ? Map.of() : Map.copyOf(entityLines);
    }

    /**
     * 取某指标定义的源文件相对路径。
     *
     * <p>溯源要求「可反查到具体的本体定义位置」——
     * 光有指标标识不够，得知道它写在哪个文件的哪一行。
     *
     * @param metricId 指标标识
     * @return 源文件相对路径；未登记时返回 {@code null}
     */
    public String sourceOfMetric(String metricId) {
        return sources.get(metricId);
    }

    /**
     * 取某指标的源文件行号。
     *
     * @param metricId 指标标识
     * @return 行号；未登记时返回哨兵值 0
     */
    public int lineOfMetric(String metricId) {
        return metricLines.getOrDefault(metricId, ValidationIssue.UNKNOWN_LINE);
    }

    /**
     * 取某维度的源文件行号。
     *
     * @param dimensionId 维度标识
     * @return 行号；未登记时返回哨兵值 0
     */
    public int lineOfDimension(String dimensionId) {
        return dimensionLines.getOrDefault(dimensionId, ValidationIssue.UNKNOWN_LINE);
    }

    /**
     * 取某实体的源文件行号。
     *
     * @param entityId 实体标识
     * @return 行号；未登记时返回哨兵值 0
     */
    public int lineOfEntity(String entityId) {
        return entityLines.getOrDefault(entityId, ValidationIssue.UNKNOWN_LINE);
    }

    /**
     * 取维度标识 → 主题域的映射。
     *
     * @return 维度主题域映射
     */
    public Map<String, String> dimensionDomains() {
        Map<String, String> domains = new LinkedHashMap<>();
        for (DimensionDefinition dimension : dimensions.values()) {
            domains.put(dimension.dimensionId(), dimension.subjectDomain());
        }
        return domains;
    }

    /**
     * 取全部定义标识（指标、维度、实体）。
     *
     * @return 定义标识列表
     */
    public List<String> allDefinitionIds() {
        List<String> ids = new ArrayList<>();
        ids.addAll(metrics.keySet());
        ids.addAll(dimensions.keySet());
        ids.addAll(entities.keySet());
        return List.copyOf(ids);
    }
}
