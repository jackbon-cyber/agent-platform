package io.github.itaudio.agentplatform.bi.semantic;

import java.util.List;
import java.util.Objects;

/**
 * 指标定义 —— 一项业务指标的口径表述。
 *
 * <p><b>为什么指标必须有口径表达式</b>：
 * 同一个「销售额」在不同部门有不同算法 ——
 * 含税还是不含税、退款是否冲减、按下单时间还是支付时间。
 * 没有口径表达式的指标等于把「口径」这个词留空，
 * 同一份报表在不同人手里会得出不同数字，
 * 而这种分歧在业务上往往到季度对账才暴露。
 *
 * <p><b>为什么口径带版本</b>：
 * 口径会变（业务调整了退款处理规则）。
 * 版本号让「这个数字是用哪版口径算出来的」可回答 ——
 * 取数结果必须能反查口径定义，口径定义必须能定位到具体版本。
 *
 * @param metricId     指标标识；不可为空白
 * @param name         指标显示名；不可为空白
 * @param expression   口径表达式；不可为空白（校验规则：指标必须绑定口径）
 * @param unit         计量单位；不可为 {@code null}
 * @param version      口径版本；不可为空白
 * @param subjectDomain 所属主题域；不可为空白（校验规则：依赖的维度须同主题域）
 * @param dimensionIds 依赖的维度标识；不可为 {@code null}
 * @param sourceTable  口径所依赖的物理表；不可为空白
 * @param sourceFields 口径所依赖的物理字段；不可为 {@code null}
 * @param deprecated   是否已废弃；废弃指标不进入语义层的可用集合
 */
public record MetricDefinition(
        String metricId,
        String name,
        String expression,
        String unit,
        String version,
        String subjectDomain,
        List<String> dimensionIds,
        String sourceTable,
        List<String> sourceFields,
        boolean deprecated) {

    /**
     * 规范化构造：校验必填项并冻结集合。
     *
     * <p><b>为什么在构造期就拒绝空口径</b>：
     * 「指标必须有口径」是业务完整性规则，
     * 而构造器是这条规则最早、最难绕过的落点 ——
     * 校验器能查出来，但构造器能保证「不存在的对象」根本造不出来。
     *
     * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
     */
    public MetricDefinition {
        metricId = requireText(metricId, "指标标识");
        name = requireText(name, "指标显示名");
        expression = requireText(expression, "指标口径表达式");
        unit = unit == null ? "" : unit;
        version = requireText(version, "口径版本");
        subjectDomain = requireText(subjectDomain, "指标所属主题域");
        dimensionIds = dimensionIds == null ? List.of() : List.copyOf(dimensionIds);
        sourceTable = requireText(sourceTable, "指标来源物理表");
        sourceFields = sourceFields == null ? List.of() : List.copyOf(sourceFields);
    }

    /**
     * 判断该指标依赖的维度是否都属于给定主题域。
     *
     * <p>调用方需自行提供「维度 → 主题域」的映射；
     * 本方法只回答「<b>这些</b>维度是否同域」，不解析维度本身。
     *
     * @param domainOf 维度标识 → 主题域的映射；不可为 {@code null}
     * @return 全部同域时为 {@code true}
     */
    public boolean dependsOnlyOnDomain(java.util.Map<String, String> domainOf) {
        Objects.requireNonNull(domainOf, "维度主题域映射不能为空");
        for (String dimensionId : dimensionIds) {
            String domain = domainOf.get(dimensionId);
            if (domain == null || !domain.equals(subjectDomain)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 校验文本非空并去除首尾空白。
     *
     * @param value  原值
     * @param label  字段名（用于报错信息）
     * @return 去空白后的值
     * @throws IllegalArgumentException 值为空时抛出
     */
    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        return value.trim();
    }
}
