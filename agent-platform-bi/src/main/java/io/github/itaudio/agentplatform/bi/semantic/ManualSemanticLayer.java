package io.github.itaudio.agentplatform.bi.semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 手工语义层 —— 阶段一的实现，从硬编码的定义列表构建语义层。
 *
 * <p><b>为什么这是一个「刻意的临时形态」</b>：
 * 本体的路径是<b>反抽取</b> —— 先有真实可用的实现，再从它反推出本体，
 * 最后由本体重新生成并与手工实现逐条比对。
 * 若一开始就写本体，得到的是「纸面上优雅但与真实实现对不上」的本体。
 * 手工实现是反抽取的**输入**，不是最终形态。
 *
 * <p><b>它与 {@link OntologySemanticLayer} 共享同一个契约</b> ——
 * 这正是「行为可比对」的前提。
 *
 * <p><b>为什么手工实现要过滤废弃定义</b>：
 * 废弃（{@code deprecated}）的定义仍留在本体里供历史结果解释，
 * 但<b>不进入语义层的可用集合</b> ——
 * 否则「废弃字段不出现在 SQL 中」这条约束就没有执行的地方。
 */
public final class ManualSemanticLayer implements SemanticLayer {

    /** 指标定义（按标识索引）。 */
    private final Map<String, MetricDefinition> metrics;

    /** 维度定义（按标识索引）。 */
    private final Map<String, DimensionDefinition> dimensions;

    /** 实体映射（按标识索引）。 */
    private final Map<String, EntityMapping> entities;

    /** 口径版本。 */
    private final String caliberVersion;

    /**
     * 以定义列表构造语义层。
     *
     * @param metrics        指标定义；不可为 {@code null}
     * @param dimensions     维度定义；不可为 {@code null}
     * @param entities       实体映射；不可为 {@code null}
     * @param caliberVersion 口径版本；不可为空白
     */
    public ManualSemanticLayer(
            List<MetricDefinition> metrics,
            List<DimensionDefinition> dimensions,
            List<EntityMapping> entities,
            String caliberVersion) {
        if (metrics == null) {
            throw new IllegalArgumentException("指标定义列表不能为空");
        }
        if (dimensions == null) {
            throw new IllegalArgumentException("维度定义列表不能为空");
        }
        if (entities == null) {
            throw new IllegalArgumentException("实体映射列表不能为空");
        }
        if (caliberVersion == null || caliberVersion.isBlank()) {
            throw new IllegalArgumentException("口径版本不能为空");
        }
        this.metrics = indexMetrics(metrics);
        this.dimensions = indexDimensions(dimensions);
        this.entities = indexEntities(entities);
        this.caliberVersion = caliberVersion.trim();
    }

    /**
     * 索引指标定义，跳过已废弃的。
     *
     * @param metrics 指标定义列表
     * @return 索引结果
     */
    private static Map<String, MetricDefinition> indexMetrics(List<MetricDefinition> metrics) {
        Map<String, MetricDefinition> indexed = new LinkedHashMap<>();
        for (MetricDefinition metric : metrics) {
            if (!metric.deprecated()) {
                indexed.put(metric.metricId(), metric);
            }
        }
        return Map.copyOf(indexed);
    }

    /**
     * 索引维度定义，跳过已废弃的。
     *
     * @param dimensions 维度定义列表
     * @return 索引结果
     */
    private static Map<String, DimensionDefinition> indexDimensions(
            List<DimensionDefinition> dimensions) {
        Map<String, DimensionDefinition> indexed = new LinkedHashMap<>();
        for (DimensionDefinition dimension : dimensions) {
            if (!dimension.deprecated()) {
                indexed.put(dimension.dimensionId(), dimension);
            }
        }
        return Map.copyOf(indexed);
    }

    /**
     * 索引实体映射，跳过已废弃的。
     *
     * @param entities 实体映射列表
     * @return 索引结果
     */
    private static Map<String, EntityMapping> indexEntities(List<EntityMapping> entities) {
        Map<String, EntityMapping> indexed = new LinkedHashMap<>();
        for (EntityMapping entity : entities) {
            if (!entity.deprecated()) {
                indexed.put(entity.entityId(), entity);
            }
        }
        return Map.copyOf(indexed);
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
        return caliberVersion;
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
