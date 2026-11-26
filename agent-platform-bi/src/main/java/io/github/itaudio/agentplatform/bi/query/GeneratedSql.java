package io.github.itaudio.agentplatform.bi.query;

import java.util.List;

/**
 * 生成的 SQL —— SQL 文本与它的溯源信息。
 *
 * <p><b>为什么溯源与 SQL 文本绑在一个对象里</b>：
 * 溯源不是「事后补的注释」，它是 SQL 的<b>组成部分</b>。
 * 若两者分开传，取数结果就可能只带着 SQL 而丢了溯源 ——
 * 而「结果可反查口径」正是 spec 的硬要求。
 * 绑在一起，丢了一个就等于两个都没有。
 *
 * @param sql             SQL 文本；不可为空白
 * @param usedMetricIds   用到的指标标识；不可为 {@code null}
 * @param usedDimensionIds 用到的维度标识；不可为 {@code null}
 * @param usedTables      用到的物理表；不可为 {@code null}
 * @param caliberVersion  口径版本；不可为空白
 */
public record GeneratedSql(
        String sql,
        List<String> usedMetricIds,
        List<String> usedDimensionIds,
        List<String> usedTables,
        String caliberVersion) {

    /**
     * 规范化构造：校验必填项并冻结集合。
     *
     * @throws IllegalArgumentException 任一必填项缺失或非法时抛出
     */
    public GeneratedSql {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("SQL 文本不能为空");
        }
        sql = sql.trim();
        usedMetricIds = usedMetricIds == null ? List.of() : List.copyOf(usedMetricIds);
        usedDimensionIds = usedDimensionIds == null ? List.of() : List.copyOf(usedDimensionIds);
        usedTables = usedTables == null ? List.of() : List.copyOf(usedTables);
        if (caliberVersion == null || caliberVersion.isBlank()) {
            throw new IllegalArgumentException("口径版本不能为空");
        }
        caliberVersion = caliberVersion.trim();
    }
}
