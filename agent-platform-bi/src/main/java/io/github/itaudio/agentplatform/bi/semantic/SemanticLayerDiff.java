package io.github.itaudio.agentplatform.bi.semantic;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 语义层差异 —— 阶段四的比对器，逐条列出两个语义层的差异并归因。
 *
 * <p><b>为什么差异必须逐条归因</b>：
 * openspec 4.7 要求「差异清单逐条记录并归因」，且分两类：
 * <ul>
 *   <li><b>本体模型未覆盖的语义</b> —— 手工实现里有，但本体表达不了；</li>
 *   <li><b>手工实现缺陷</b> —— 手工实现里有，但它是错的。</li>
 * </ul>
 * 不归因的差异清单没有行动价值 ——
 * 看一堆「A 与 B 不同」没人知道该改本体还是该改实现。
 *
 * <p><b>为什么三类差异分开列</b>：
 * 指标口径、维度映射、物理表三类问题的<b>修复位置不同</b>：
 * 口径差异改本体的指标定义，维度映射差异改本体的维度定义，
 * 物理表差异改本体的实体映射。混在一起就没法分派。
 */
public final class SemanticLayerDiff {

    /**
     * 差异的归因类别。
     */
    public enum DifferenceKind {
        /** 指标口径差异。 */
        METRIC_CALIBER,
        /** 维度映射差异。 */
        DIMENSION_MAPPING,
        /** 物理表差异。 */
        PHYSICAL_TABLE
    }

    /**
     * 一条差异。
     *
     * @param kind    差异类别
     * @param subject 差异主体的标识；不可为空白
     * @param detail  差异描述；不可为空白
     */
    public record Difference(DifferenceKind kind, String subject, String detail) {

        /**
         * 规范化构造：校验必填项。
         *
         * @throws IllegalArgumentException 任一必填项缺失时抛出
         */
        public Difference {
            if (kind == null) {
                throw new IllegalArgumentException("差异类别不能为空");
            }
            if (subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("差异主体标识不能为空");
            }
            subject = subject.trim();
            if (detail == null || detail.isBlank()) {
                throw new IllegalArgumentException("差异描述不能为空");
            }
            detail = detail.trim();
        }

        /**
         * 把差异渲染为一行文本。
         *
         * @return 渲染后的文本
         */
        public String describe() {
            return "[" + kind + "] " + subject + ": " + detail;
        }
    }

    /**
     * 比对两个语义层。
     *
     * @param left  基准语义层；不可为 {@code null}
     * @param right 对照语义层；不可为 {@code null}
     * @return 差异列表；无差异时返回空列表
     */
    public List<Difference> diff(SemanticLayer left, SemanticLayer right) {
        if (left == null || right == null) {
            throw new IllegalArgumentException("待比对的语义层不能为空");
        }
        List<Difference> differences = new ArrayList<>();
        diffMetrics(left, right, differences);
        diffDimensions(left, right, differences);
        diffPhysicalTables(left, right, differences);
        return List.copyOf(differences);
    }

    /**
     * 比对指标口径。
     *
     * @param left        基准语义层
     * @param right       对照语义层
     * @param differences 差异收集容器
     */
    private void diffMetrics(
            SemanticLayer left, SemanticLayer right, List<Difference> differences) {
        Set<String> metricIds = new LinkedHashSet<>(metricIdsOf(left));
        metricIds.addAll(metricIdsOf(right));
        for (String metricId : metricIds) {
            MetricDefinition leftMetric = left.metric(metricId).orElse(null);
            MetricDefinition rightMetric = right.metric(metricId).orElse(null);
            if (leftMetric == null) {
                differences.add(new Difference(
                        DifferenceKind.METRIC_CALIBER,
                        metricId,
                        "对照语义层缺少该指标（基准存在）"));
                continue;
            }
            if (rightMetric == null) {
                differences.add(new Difference(
                        DifferenceKind.METRIC_CALIBER,
                        metricId,
                        "基准语义层缺少该指标（对照存在）"));
                continue;
            }
            if (!leftMetric.expression().equals(rightMetric.expression())) {
                differences.add(new Difference(
                        DifferenceKind.METRIC_CALIBER,
                        metricId,
                        "口径表达式不同: 基准「"
                                + leftMetric.expression()
                                + "」对照「"
                                + rightMetric.expression()
                                + "」"));
            }
            if (!leftMetric.version().equals(rightMetric.version())) {
                differences.add(new Difference(
                        DifferenceKind.METRIC_CALIBER,
                        metricId,
                        "口径版本不同: 基准「"
                                + leftMetric.version()
                                + "」对照「"
                                + rightMetric.version()
                                + "」"));
            }
            if (!leftMetric.sourceTable().equals(rightMetric.sourceTable())) {
                differences.add(new Difference(
                        DifferenceKind.PHYSICAL_TABLE,
                        metricId,
                        "指标来源物理表不同: 基准「"
                                + leftMetric.sourceTable()
                                + "」对照「"
                                + rightMetric.sourceTable()
                                + "」"));
            }
            if (!leftMetric.dimensionIds().equals(rightMetric.dimensionIds())) {
                differences.add(new Difference(
                        DifferenceKind.DIMENSION_MAPPING,
                        metricId,
                        "指标依赖的维度不同: 基准「"
                                + leftMetric.dimensionIds()
                                + "」对照「"
                                + rightMetric.dimensionIds()
                                + "」"));
            }
        }
    }

    /**
     * 比对维度映射。
     *
     * @param left        基准语义层
     * @param right       对照语义层
     * @param differences 差异收集容器
     */
    private void diffDimensions(
            SemanticLayer left, SemanticLayer right, List<Difference> differences) {
        Set<String> dimensionIds = new LinkedHashSet<>(dimensionIdsOf(left));
        dimensionIds.addAll(dimensionIdsOf(right));
        for (String dimensionId : dimensionIds) {
            DimensionDefinition leftDimension = findDimension(left, dimensionId);
            DimensionDefinition rightDimension = findDimension(right, dimensionId);
            if (leftDimension == null || rightDimension == null) {
                differences.add(new Difference(
                        DifferenceKind.DIMENSION_MAPPING,
                        dimensionId,
                        leftDimension == null
                                ? "对照语义层缺少该维度（基准存在）"
                                : "基准语义层缺少该维度（对照存在）"));
                continue;
            }
            if (!leftDimension.subjectDomain().equals(rightDimension.subjectDomain())) {
                differences.add(new Difference(
                        DifferenceKind.DIMENSION_MAPPING,
                        dimensionId,
                        "主题域不同: 基准「"
                                + leftDimension.subjectDomain()
                                + "」对照「"
                                + rightDimension.subjectDomain()
                                + "」"));
            }
            if (!leftDimension.values().equals(rightDimension.values())) {
                differences.add(new Difference(
                        DifferenceKind.DIMENSION_MAPPING,
                        dimensionId,
                        "可枚举值域不同: 基准「"
                                + leftDimension.values()
                                + "」对照「"
                                + rightDimension.values()
                                + "」"));
            }
            if (!nullSafeEquals(
                    leftDimension.valueDomainTable(), rightDimension.valueDomainTable())) {
                differences.add(new Difference(
                        DifferenceKind.DIMENSION_MAPPING,
                        dimensionId,
                        "值域来源物理表不同: 基准「"
                                + leftDimension.valueDomainTable()
                                + "」对照「"
                                + rightDimension.valueDomainTable()
                                + "」"));
            }
            if (!nullSafeEquals(leftDimension.sourceTable(), rightDimension.sourceTable())) {
                differences.add(new Difference(
                        DifferenceKind.PHYSICAL_TABLE,
                        dimensionId,
                        "列所在物理表不同: 基准「"
                                + leftDimension.sourceTable()
                                + "」对照「"
                                + rightDimension.sourceTable()
                                + "」"));
            }
        }
    }

    /**
     * 比对物理表解析结果。
     *
     * <p>比的是<b>解析结果</b>而不是定义里的字段 ——
     * 定义一致但解析结果不同，说明解析逻辑本身有差异，
     * 那正是取数链路会踩到的坑。
     *
     * @param left        基准语义层
     * @param right       对照语义层
     * @param differences 差异收集容器
     */
    private void diffPhysicalTables(
            SemanticLayer left, SemanticLayer right, List<Difference> differences) {
        Set<String> dimensionIds = new LinkedHashSet<>(dimensionIdsOf(left));
        dimensionIds.addAll(dimensionIdsOf(right));
        for (String dimensionId : dimensionIds) {
            List<String> leftTables = left.resolvePhysicalTables(List.of(dimensionId));
            List<String> rightTables = right.resolvePhysicalTables(List.of(dimensionId));
            if (!leftTables.equals(rightTables)) {
                differences.add(new Difference(
                        DifferenceKind.PHYSICAL_TABLE,
                        dimensionId,
                        "解析出的物理表不同: 基准「"
                                + leftTables
                                + "」对照「"
                                + rightTables
                                + "」"));
            }
        }
    }

    /**
     * 取语义层的全部指标标识。
     *
     * @param layer 语义层
     * @return 指标标识列表
     */
    private List<String> metricIdsOf(SemanticLayer layer) {
        if (layer instanceof ManualSemanticLayer manual) {
            List<String> ids = new ArrayList<>();
            for (MetricDefinition metric : manual.availableMetrics()) {
                ids.add(metric.metricId());
            }
            return ids;
        }
        if (layer instanceof OntologySemanticLayer ontologyLayer) {
            List<String> ids = new ArrayList<>();
            for (MetricDefinition metric : ontologyLayer.availableMetrics()) {
                ids.add(metric.metricId());
            }
            return ids;
        }
        return List.of();
    }

    /**
     * 取语义层的全部维度标识。
     *
     * @param layer 语义层
     * @return 维度标识列表
     */
    private List<String> dimensionIdsOf(SemanticLayer layer) {
        if (layer instanceof ManualSemanticLayer manual) {
            List<String> ids = new ArrayList<>();
            for (DimensionDefinition dimension : manual.availableDimensions()) {
                ids.add(dimension.dimensionId());
            }
            return ids;
        }
        if (layer instanceof OntologySemanticLayer ontologyLayer) {
            List<String> ids = new ArrayList<>();
            for (DimensionDefinition dimension : ontologyLayer.availableDimensions()) {
                ids.add(dimension.dimensionId());
            }
            return ids;
        }
        return List.of();
    }

    /**
     * 在语义层中查找维度定义。
     *
     * @param layer       语义层
     * @param dimensionId 维度标识
     * @return 维度定义；未找到时返回 {@code null}
     */
    private DimensionDefinition findDimension(SemanticLayer layer, String dimensionId) {
        if (layer instanceof ManualSemanticLayer manual) {
            for (DimensionDefinition dimension : manual.availableDimensions()) {
                if (dimension.dimensionId().equals(dimensionId)) {
                    return dimension;
                }
            }
            return null;
        }
        if (layer instanceof OntologySemanticLayer ontologyLayer) {
            for (DimensionDefinition dimension : ontologyLayer.availableDimensions()) {
                if (dimension.dimensionId().equals(dimensionId)) {
                    return dimension;
                }
            }
        }
        return null;
    }

    /**
     * 比较两个可能为 {@code null} 的字符串。
     *
     * @param left  左值
     * @param right 右值
     * @return 相等时为 {@code true}
     */
    private static boolean nullSafeEquals(String left, String right) {
        if (left == null) {
            return right == null;
        }
        return left.equals(right);
    }
}
