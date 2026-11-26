package io.github.itaudio.agentplatform.bi.query;

import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 语义查询解析器 —— 把「指标 + 维度 + 槽位」解析成可执行的取数请求。
 *
 * <p><b>为什么解析器只做「查语义层 + 合并槽位」两件事</b>：
 * 解析的产物必须<b>完全来自语义层</b>。
 * 若解析器自己决定「用哪个表」「取哪个字段」，
 * 语义层就退化成了文档而不是约束 ——
 * 那时「未在语义层中登记的对象不被使用」这条 spec 要求就无从强制。
 *
 * <p><b>为什么未登记的对象要抛异常而不是忽略</b>：
 * 忽略意味着「用户要的指标不存在」变成「返回了一个没有过滤条件的结果」——
 * 一个看起来合理但完全错误的数字。
 * 静默降级在取数场景里是最危险的失败模式。
 */
public final class SemanticQueryResolver {

    /** 语义层。 */
    private final SemanticLayer semanticLayer;

    /**
     * 以语义层创建。
     *
     * @param semanticLayer 语义层；不可为 {@code null}
     * @throws IllegalArgumentException 语义层为 {@code null} 时抛出
     */
    public SemanticQueryResolver(SemanticLayer semanticLayer) {
        if (semanticLayer == null) {
            throw new IllegalArgumentException("语义层不能为空");
        }
        this.semanticLayer = semanticLayer;
    }

    /**
     * 解析一个取数请求。
     *
     * @param request 取数请求；不可为 {@code null}
     * @return 已解析的取数请求
     * @throws IllegalArgumentException 指标或维度未在语义层登记时抛出
     */
    public ResolvedQuery resolve(ResolvedQuery.Request request) {
        if (request == null) {
            throw new IllegalArgumentException("取数请求不能为空");
        }
        MetricDefinition metric = requireMetric(request.metricId());
        List<String> dimensionIds = requireRegisteredDimensions(request.dimensionIds());
        Map<String, String> filters = requireDeclaredFilters(
                request.mergeSlots(), dimensionIds, metric);

        List<String> physicalTables = resolvePhysicalTables(metric, dimensionIds);
        return new ResolvedQuery(metric.metricId(), dimensionIds, filters, physicalTables);
    }

    /**
     * 取指标定义；未登记时抛出可定位的异常。
     *
     * @param metricId 指标标识
     * @return 指标定义
     */
    private MetricDefinition requireMetric(String metricId) {
        return semanticLayer.metric(metricId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "指标未在语义层中登记: " + metricId));
    }

    /**
     * 校验全部维度已在语义层登记。
     *
     * @param dimensionIds 维度标识清单
     * @return 维度标识清单
     */
    private List<String> requireRegisteredDimensions(List<String> dimensionIds) {
        for (String dimensionId : dimensionIds) {
            if (dimensionId == null || dimensionId.isBlank()) {
                throw new IllegalArgumentException("维度标识不能为空");
            }
            if (semanticLayer.dimension(dimensionId).isEmpty()) {
                throw new IllegalArgumentException(
                        "维度未在语义层中登记: " + dimensionId);
            }
        }
        return List.copyOf(dimensionIds);
    }

    /**
     * 校验过滤条件只作用于已声明的维度。
     *
     * <p><b>为什么过滤到未声明的维度也要拒绝</b>：
     * 过滤条件会进 SQL 的 WHERE 子句。
     * 过滤到一个语义层没登记的字段，等于让 SQL 引用了
     * 一个「平台不知道自己语义」的列 ——
     * 那列的取值含义无从解释，出来的数字也就无从判断对错。
     *
     * @param filters      合并后的过滤条件
     * @param dimensionIds 本次声明的维度标识
     * @param metric       指标定义
     * @return 过滤条件
     */
    private Map<String, String> requireDeclaredFilters(
            Map<String, String> filters, List<String> dimensionIds, MetricDefinition metric) {
        List<String> allowed = new ArrayList<>(dimensionIds);
        for (String metricDimension : metric.dimensionIds()) {
            if (!allowed.contains(metricDimension)) {
                allowed.add(metricDimension);
            }
        }
        for (String dimensionId : filters.keySet()) {
            if (!allowed.contains(dimensionId)) {
                throw new IllegalArgumentException(
                        "过滤条件作用于未声明的维度: " + dimensionId);
            }
        }
        return Map.copyOf(filters);
    }

    /**
     * 解析物理表 —— 指标自身的来源表加上各维度的来源表。
     *
     * @param metric       指标定义
     * @param dimensionIds 维度标识清单
     * @return 物理表清单（去重，保持首次出现顺序）
     */
    private List<String> resolvePhysicalTables(
            MetricDefinition metric, List<String> dimensionIds) {
        List<String> tables = new ArrayList<>();
        tables.add(metric.sourceTable());
        for (String table : semanticLayer.resolvePhysicalTables(dimensionIds)) {
            if (!tables.contains(table)) {
                tables.add(table);
            }
        }
        return List.copyOf(tables);
    }
}
