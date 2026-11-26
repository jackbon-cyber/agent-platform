package io.github.itaudio.agentplatform.bi.query;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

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

    /** 口径表达式中 WHERE 子句的关键字。 */
    private static final String WHERE_KEYWORD = "WHERE";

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

        // 口径表达式自带的过滤条件（如 status = 'PAID'）与用户槽位过滤**合并**到同一个 WHERE。
        // 分开写会产生两个 WHERE，那不是合法的 SQL。
        List<String> conditions = new ArrayList<>();
        conditions.addAll(metricConditions(metric));
        conditions.addAll(buildConditions(dimensions, filters));
        if (!conditions.isEmpty()) {
            builder.append(" WHERE ");
            builder.append(String.join(" AND ", conditions));
        }

        // 有维度列就必须分组 —— 聚合值与非聚合列同时出现在 SELECT 里时，
        // SQL 标准要求非聚合列出现在 GROUP BY 中。缺了它，SQL 在数据库侧直接报错。
        if (!dimensions.isEmpty()) {
            builder.append(" GROUP BY ");
            List<String> groupFields = new ArrayList<>();
            for (DimensionDefinition dimension : dimensions) {
                groupFields.add(dimension.sourceField());
            }
            builder.append(String.join(", ", groupFields));
        }
        return builder.toString();
    }

    /**
     * 提取口径表达式自带的过滤条件。
     *
     * <p><b>为什么口径里可以带 WHERE</b>：
     * 「销售额只算已支付订单」这条规则<b>属于口径</b>，不属于用户的过滤条件。
     * 它必须跟着指标走 —— 否则「销售额」会因为用户没加过滤条件而把待付款也算进去，
     * 同一个指标在不同问法下给出不同数字。
     *
     * <p><b>为什么必须拆出来而不是直接内联</b>：
     * 口径表达式的形态是 {@code SUM(...) WHERE <条件>}，
     * 直接放进 SELECT 列表会得到
     * {@code SELECT SUM(...) WHERE ... AS metric_value} —— 语法错误。
     * 拆成「聚合部分 + 条件部分」后，条件才能与用户过滤条件合并进同一个 WHERE 子句。
     *
     * @param metric 指标定义
     * @return 条件片段清单；口径无自带条件时返回空列表
     */
    private List<String> metricConditions(MetricDefinition metric) {
        String expression = metric.expression();
        int whereIndex = indexOfWhereClause(expression);
        if (whereIndex < 0) {
            return List.of();
        }
        String condition = expression.substring(whereIndex + WHERE_KEYWORD.length()).trim();
        if (condition.isEmpty()) {
            return List.of();
        }
        return List.of(stripTableQualifier(condition, metric));
    }

    /**
     * 渲染指标的聚合表达式。
     *
     * <p><b>为什么口径表达式直接进 SQL</b>：
     * 口径表达式是本体里的<b>唯一定义</b>。
     * 若生成器另写一套聚合逻辑，就出现了「第二份口径」——
     * 那正是 spec 要消灭的东西（「同一个指标只有一种口径」）。
     *
     * <p><b>为什么要剥掉 WHERE 子句与表限定前缀</b>：
     * 口径表达式写作 {@code SUM(order.amount_paid - order.refund_amount) WHERE order.status = 'PAID'}，
     * 其中：
     * <ul>
     *   <li>{@code WHERE ...} —— 属于过滤条件，由 {@link #metricConditions} 拆出并入 WHERE 子句</li>
     *   <li>{@code order.} 前缀 —— 表限定符在多表场景下有意义，
     *       但在本生成器里 FROM 子句已声明了唯一的表，
     *       保留前缀反而会与实际表名不符（本体里写的是逻辑别名 {@code order}，
     *       而物理表叫 {@code sales_order}）</li>
     * </ul>
     * 两者不处理，生成的 SQL 就是语法错误。
     *
     * @param metric 指标定义
     * @return 聚合表达式
     */
    private String aggregationOf(MetricDefinition metric) {
        String expression = metric.expression();
        int whereIndex = indexOfWhereClause(expression);
        if (whereIndex >= 0) {
            expression = expression.substring(0, whereIndex).trim();
        }
        expression = stripTableQualifier(expression, metric);
        return expression.contains("(") ? expression : "SUM(" + expression + ")";
    }

    /**
     * 定位口径表达式中 WHERE 子句的起始位置。
     *
     * <p><b>为什么不能用简单的 {@code indexOf("WHERE")}</b>：
     * 口径里可能出现含 WHERE 字样的字符串字面量，
     * 或者列名里含 where（如 {@code somewhere}）。
     * 因此必须按<b>单词边界</b>匹配。
     *
     * @param expression 口径表达式
     * @return WHERE 的起始下标；无 WHERE 时返回 -1
     */
    private int indexOfWhereClause(String expression) {
        int fromIndex = 0;
        while (true) {
            int found = expression.indexOf(WHERE_KEYWORD, fromIndex);
            if (found < 0) {
                return -1;
            }
            boolean boundaryBefore =
                    found == 0 || !isWordCharacter(expression.charAt(found - 1));
            int endIndex = found + WHERE_KEYWORD.length();
            boolean boundaryAfter =
                    endIndex >= expression.length() || !isWordCharacter(expression.charAt(endIndex));
            if (boundaryBefore && boundaryAfter) {
                return found;
            }
            fromIndex = found + 1;
        }
    }

    /**
     * 剥掉表达式中的表限定前缀。
     *
     * <p><b>为什么按「已知字段」剥而不是按「物理表名」剥</b>：
     * 本体里的口径常写成 {@code order.amount_paid} 这种带<b>逻辑别名</b>的形式，
     * 而逻辑别名未必等于物理表名（本体写 {@code order}，物理表叫 {@code sales_order}）。
     * 按物理表名剥根本剥不掉；按别名猜又可能猜错。
     *
     * <p><b>为什么按字段名剥是安全的</b>：
     * 只剥「限定符 + 已知 sourceField」的组合 ——
     * 若某个限定符后面跟的不是本指标的源字段，它<b>不会</b>被剥掉。
     * 而本生成器只处理单表查询（FROM 子句声明唯一的物理表），
     * 因此不存在「需要保留跨表限定符」的场景。
     *
     * @param metric 指标定义
     * @param expression 表达式
     * @return 剥掉限定前缀后的表达式
     */
    private String stripTableQualifier(String expression, MetricDefinition metric) {
        String stripped = expression;
        for (String sourceField : metric.sourceFields()) {
            // 匹配形如 order.amount_paid 的「限定符.字段」，只替换字段部分。
            Pattern qualifierPattern = Pattern.compile(
                    "\\b[A-Za-z_][A-Za-z0-9_]*\\.(" + Pattern.quote(sourceField) + ")\\b");
            stripped = qualifierPattern.matcher(stripped).replaceAll("$1");
        }
        return stripped;
    }

    /**
     * 判断字符是否构成单词的一部分。
     *
     * @param character 字符
     * @return 是字母、数字或下划线时为 {@code true}
     */
    private boolean isWordCharacter(char character) {
        return Character.isLetterOrDigit(character) || character == '_';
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
