package io.github.itaudio.agentplatform.bi.semantic;

import io.github.itaudio.agentplatform.bi.ontology.BiOntology;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 本体生成的语义层 —— 阶段三的实现，由本体反向抽取后重新生成。
 *
 * <p><b>为什么它与 {@link ManualSemanticLayer} 必须行为一致</b>：
 * openspec 4.7 要求「生成物与手工实现在行为上一致」。
 * 「一致」不是靠人工核对，而是靠两者共享 {@link SemanticLayer} 契约 ——
 * 同一个问题问两个实现，答案必须相同，
 * 差异由 {@link SemanticLayerDiff} 逐条列出并归因。
 *
 * <p><b>为什么它也过滤废弃定义</b>：
 * 与手工实现同口径 —— 废弃的定义不进可用集合，
 * 「废弃字段不出现在 SQL 中」这条约束才有两个一致的执行点。
 */
public final class OntologySemanticLayer implements SemanticLayer {

    /** 本体快照。 */
    private final BiOntology ontology;

    /** 可用指标（已过滤废弃）。 */
    private final java.util.Map<String, MetricDefinition> metrics;

    /** 可用维度（已过滤废弃）。 */
    private final java.util.Map<String, DimensionDefinition> dimensions;

    /** 可用实体映射（已过滤废弃）。 */
    private final java.util.Map<String, EntityMapping> entities;

    /**
     * 以本体快照构造语义层。
     *
     * @param ontology 本体快照；不可为 {@code null}
     */
    public OntologySemanticLayer(BiOntology ontology) {
        if (ontology == null) {
            throw new IllegalArgumentException("本体快照不能为空");
        }
        this.ontology = ontology;
        this.metrics = filterMetrics(ontology);
        this.dimensions = filterDimensions(ontology);
        this.entities = filterEntities(ontology);
    }

    /**
     * 过滤出可用指标。
     *
     * @param ontology 本体快照
     * @return 可用指标索引
     */
    private static java.util.Map<String, MetricDefinition> filterMetrics(BiOntology ontology) {
        java.util.Map<String, MetricDefinition> filtered = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, MetricDefinition> entry : ontology.metrics().entrySet()) {
            if (!entry.getValue().deprecated()) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return java.util.Map.copyOf(filtered);
    }

    /**
     * 过滤出可用维度。
     *
     * @param ontology 本体快照
     * @return 可用维度索引
     */
    private static java.util.Map<String, DimensionDefinition> filterDimensions(
            BiOntology ontology) {
        java.util.Map<String, DimensionDefinition> filtered = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, DimensionDefinition> entry
                : ontology.dimensions().entrySet()) {
            if (!entry.getValue().deprecated()) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return java.util.Map.copyOf(filtered);
    }

    /**
     * 过滤出可用实体映射。
     *
     * @param ontology 本体快照
     * @return 可用实体映射索引
     */
    private static java.util.Map<String, EntityMapping> filterEntities(BiOntology ontology) {
        java.util.Map<String, EntityMapping> filtered = new java.util.LinkedHashMap<>();
        for (java.util.Map.Entry<String, EntityMapping> entry : ontology.entities().entrySet()) {
            if (!entry.getValue().deprecated()) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return java.util.Map.copyOf(filtered);
    }

    @Override
    public Optional<MetricDefinition> metric(String metricId) {
        if (metricId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(metrics.get(metricId));
    }

    @Override
    public List<DimensionDefinition> dimensionsOf(String subjectDomain) {
        if (subjectDomain == null) {
            return List.of();
        }
        List<DimensionDefinition> matched = new ArrayList<>();
        for (DimensionDefinition dimension : dimensions.values()) {
            if (dimension.subjectDomain().equals(subjectDomain)) {
                matched.add(dimension);
            }
        }
        return List.copyOf(matched);
    }

    @Override
    public List<String> resolvePhysicalTables(List<String> dimensionIds) {
        if (dimensionIds == null) {
            return List.of();
        }
        Set<String> tables = new LinkedHashSet<>();
        for (String dimensionId : dimensionIds) {
            DimensionDefinition dimension = dimensions.get(dimensionId);
            if (dimension == null) {
                continue;
            }
            if (dimension.sourceTable() != null && !dimension.sourceTable().isBlank()) {
                tables.add(dimension.sourceTable());
            }
        }
        return List.copyOf(tables);
    }

    @Override
    public Optional<DimensionDefinition> dimension(String dimensionId) {
        if (dimensionId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(dimensions.get(dimensionId));
    }

    @Override
    public List<EntityMapping> entitiesOf(String subjectDomain) {
        if (subjectDomain == null) {
            return List.of();
        }
        List<EntityMapping> matched = new ArrayList<>();
        for (EntityMapping entity : entities.values()) {
            if (entity.subjectDomain().equals(subjectDomain)) {
                matched.add(entity);
            }
        }
        return List.copyOf(matched);
    }

    @Override
    public String caliberVersion() {
        return ontology.version();
    }

    /**
     * 取全部可用指标。
     *
     * @return 可用指标列表
     */
    @Override
    public List<MetricDefinition> availableMetrics() {
        return List.copyOf(metrics.values());
    }

    /**
     * 取全部可用维度。
     *
     * @return 可用维度列表
     */
    @Override
    public List<DimensionDefinition> availableDimensions() {
        return List.copyOf(dimensions.values());
    }

    /**
     * 取全部可用实体映射。
     *
     * @return 可用实体映射列表
     */
    public List<EntityMapping> availableEntities() {
        return List.copyOf(entities.values());
    }
}
