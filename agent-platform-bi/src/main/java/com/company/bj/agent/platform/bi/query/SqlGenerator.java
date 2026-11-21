package com.company.bj.agent.platform.bi.query;

import com.company.bj.agent.platform.bi.semantic.DimensionDefinition;
import com.company.bj.agent.platform.bi.semantic.MetricDefinition;
import com.company.bj.agent.platform.bi.semantic.SemanticLayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * SQL 生成器 —— 从语义层生成可执行的只读 SQL。
 *
 * <p><b>为什么生成器只从语义层取表与字段</b>：
 * 生成器是「语义 → SQL」的唯一翻译处。
 * 一旦它接受自由文本 SQL，整条链路的可信度就归零 ——
 * 因为那个 SQL 绕过了语义层，也就绕过了口径、绕过了废弃标记、
 * 绕过了主题域一致性。
 *
 * <p><b>为什么过滤值要转义</b>：
 * 过滤值来自用户输入（「华东区' OR '1'='1」）。
 * 不转义就是 SQL 注入 —— 而且注入点恰好在「平台声称已校验过」的位置，
 * 比普通场景更危险。
 *
 * <p><b>为什么只生成 SELECT</b>：
 * 生成器没有任何写操作的分支。
 * 这一点比「生成后再用护栏检查」更强 ——
 * 护栏是<b>第二道</b>防线，第一道是「根本不生成」。
 */
public final class SqlGenerator {

    /** 语义层。 */
    private final SemanticLayer semanticLayer;

    /**
     * 以语义层创建。
     *
     * @param semanticLayer 语义层；不可为 {@code null}
     * @throws IllegalArgumentException 语义层为 {@code null} 时抛出
     */
    public SqlGenerator(SemanticLayer semanticLayer) {
        if (semanticLayer == null) {
            throw new IllegalArgumentException("语义层不能为空");
        }
        this.semanticLayer = semanticLayer;
    }

    /**
     * 生成 SQL。
     *
     * @param resolved 已解析的取数请求；不可为 {@code null}
     * @return 带溯源的 SQL
     * @throws IllegalArgumentException 指标或维度不在语义层中时抛出
     */
    public GeneratedSql generate(ResolvedQuery resolved) {
        if (resolved == null) {
            throw new IllegalArgumentException("已解析的取数请求不能为空");
        }
        MetricDefinition metric = semanticLayer.metric(resolved.metricId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "指标未在语义层中登记: " + resolved.metricId()));

        List<String> dimensionIds = resolved.dimensionIds();
        List<DimensionDefinition> dimensions = new ArrayList<>();
        for (String dimensionId : dimensionIds) {
            dimensions.add(semanticLayer.dimension(dimensionId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "维度未在语义层中登记: " + dimensionId)));
        }

        String sql = buildSelect(metric, dimensions, resolved.filters());
        return new GeneratedSql(
                sql,
                List.of(metric.metricId()),
                List.copyOf(dimensionIds),
                List.copyOf(resolved.physicalTables()),
                semanticLayer.caliberVersion());
    }

    /**
     * 构建 SELECT 语句。
     *
     * @param metric    指标定义
     * @param dimensions 维度定义清单
     * @param filters   过滤条件
     * @return SQL 文本
     */
    private String buildSelect(
            MetricDefinition metric, List<DimensionDefinition> dimensions, Map<String, String> filters) {
        StringBuilder builder = new StringBuilder();
        builder.append("SELECT ");
        builder.append(aggregationOf(metric));
        builder.append(" AS metric_value");
        for (DimensionDefinition dimension : dimensions) {
            builder.append(", ").append(dimension.sourceField());
        }
        builder.append(" FROM ").append(metric.sourceTable());

        List<String> conditions = buildConditions(dimensions, filters);
        if (!conditions.isEmpty()) {
            builder.append(" WHERE ");
            builder.append(String.join(" AND ", conditions));
        }
        return builder.toString();
    }

    /**
     * 渲染指标的聚合表达式。
     *
     * <p><b>为什么口径表达式直接进 SQL</b>：
     * 口径表达式是本体里的<b>唯一定义</b>。
     * 若生成器另写一套聚合逻辑，就出现了「第二份口径」——
     * 那正是 spec 要消灭的东西（「同一个指标只有一种口径」）。
     *
     * @param metric 指标定义
     * @return 聚合表达式
     */
    private String aggregationOf(MetricDefinition metric) {
        String expression = metric.expression();
        return expression.contains("(") ? expression : "SUM(" + expression + ")";
    }

    /**
     * 构建过滤条件。
     *
     * @param dimensions 维度定义清单
     * @param filters    过滤条件
     * @return 条件片段清单
     */
    private List<String> buildConditions(
            List<DimensionDefinition> dimensions, Map<String, String> filters) {
        List<String> conditions = new ArrayList<>();
        for (DimensionDefinition dimension : dimensions) {
            String value = filters.get(dimension.dimensionId());
            if (value == null) {
                continue;
            }
            conditions.add(dimension.sourceField() + " = '" + escapeLiteral(value) + "'");
        }
        return conditions;
    }

    /**
     * 转义 SQL 字面量。
     *
     * <p>单引号翻倍是 SQL 标准的字面量转义方式。
     *
     * @param value 原值
     * @return 转义后的字面量
     */
    private String escapeLiteral(String value) {
        return value.replace("'", "''");
    }
}
