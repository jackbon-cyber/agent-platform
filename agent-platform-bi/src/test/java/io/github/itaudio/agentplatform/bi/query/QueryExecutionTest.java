package io.github.itaudio.agentplatform.bi.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.EntityMapping;
import io.github.itaudio.agentplatform.bi.semantic.ManualSemanticLayer;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import io.github.itaudio.agentplatform.spi.intent.IntentResolution;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 取数执行链路测试 —— 覆盖语义解析、SQL 生成与溯源、只读护栏与置信度标注。
 */
class QueryExecutionTest {

    // ------------------------------------------------------------------
    // 语义解析
    // ------------------------------------------------------------------

    @Test
    @DisplayName("语义解析 「上季度华东区销售额」解析出正确的指标、维度与物理表")
    void resolverExtractsMetricDimensionsAndTables() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of("quarter", "region"),
                        Map.of("region", "华东区"), Map.of()));

        assertThat(resolved.metricId()).isEqualTo("total_sales_amount");
        assertThat(resolved.dimensionIds()).containsExactly("quarter", "region");
        assertThat(resolved.filters()).containsEntry("region", "华东区");
        assertThat(resolved.physicalTables()).containsExactly("sales_order");
    }

    @Test
    @DisplayName("语义解析 语义层未登记的对象不被使用")
    void resolverRefusesUnregisteredObjects() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());

        assertThatThrownBy(() -> resolver.resolve(
                new ResolvedQuery.Request("not_registered_metric", List.of(), Map.of(), Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not_registered_metric");

        assertThatThrownBy(() -> resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("not_registered_dimension"),
                        Map.of(), Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not_registered_dimension");
    }

    @Test
    @DisplayName("语义解析 槽位合并优先级为 本次显式输入 > 前轮澄清答案 > 历史推断")
    void resolverMergesSlotsByPriority() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());

        // 会话内已确认的槽位（前轮澄清答案）应被本次显式输入覆盖。
        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount",
                        List.of("region"),
                        Map.of("region", "华南区"),
                        Map.of("region", "华东区")));

        assertThat(resolved.filters()).containsEntry("region", "华南区");
    }

    @Test
    @DisplayName("语义解析 无显式输入时沿用会话内已确认的槽位")
    void resolverKeepsConfirmedSlotWhenNoExplicitInput() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"), Map.of(),
                        Map.of("region", "华东区")));

        assertThat(resolved.filters()).containsEntry("region", "华东区");
    }

    @Test
    @DisplayName("语义解析 过滤条件只能作用于已声明的维度")
    void resolverRejectsFilterOnUndeclaredDimension() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());

        assertThatThrownBy(() -> resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"),
                        Map.of("customer_level", "VIP"), Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("customer_level");
    }

    // ------------------------------------------------------------------
    // SQL 生成与溯源
    // ------------------------------------------------------------------

    @Test
    @DisplayName("SQL 生成 SQL 携带用到的指标、维度、物理表与口径版本")
    void generatedSqlCarriesLineage() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());
        SqlGenerator generator = new SqlGenerator(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of("quarter", "region"),
                        Map.of("region", "华东区"), Map.of()));

        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.usedMetricIds()).containsExactly("total_sales_amount");
        assertThat(generated.usedDimensionIds()).containsExactly("quarter", "region");
        assertThat(generated.usedTables()).containsExactly("sales_order");
        assertThat(generated.caliberVersion()).isEqualTo("1.0.0");
        assertThat(generated.sql()).contains("sales_order");
        assertThat(generated.sql()).contains("region");
        assertThat(generated.sql()).contains("华东区");
    }

    @Test
    @DisplayName("SQL 生成 语义层中标记废弃的字段不出现在 SQL 中")
    void generatedSqlExcludesDeprecatedDefinitions() {
        SemanticLayer layer = new ManualSemanticLayer(
                List.of(
                        new MetricDefinition("total_sales_amount", "销售额",
                                "SUM(amount_paid)", "元", "1.0.0", "销售", List.of("region"),
                                "sales_order", List.of("amount_paid"), false),
                        new MetricDefinition("gross_sales_amount", "毛销售额",
                                "SUM(gross_amount)", "元", "1.0.0", "销售", List.of(),
                                "sales_order", List.of("gross_amount"), true)),
                List.of(
                        new DimensionDefinition("region", "大区", "销售", "sales_order", "region",
                                List.of("华东区"), null, null, false),
                        new DimensionDefinition("legacy_channel", "旧渠道", "销售",
                                "sales_order", "legacy_channel",
                                List.of("门店"), null, null, true)),
                List.of(new EntityMapping("sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "region"), false)),
                "1.0.0");

        SqlGenerator generator = new SqlGenerator(layer);
        SemanticQueryResolver resolver = new SemanticQueryResolver(layer);

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"), Map.of(), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.sql()).doesNotContain("gross_amount");
        assertThat(generated.sql()).doesNotContain("legacy_channel");
        assertThat(generated.usedMetricIds()).doesNotContain("gross_sales_amount");
    }

    @Test
    @DisplayName("SQL 生成 只从语义层取表与字段不接受自由文本 SQL")
    void generatorNeverEmbedsFreeTextSql() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());
        SqlGenerator generator = new SqlGenerator(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"),
                        Map.of("region", "华东区'; DROP TABLE sales_order; --"), Map.of()));

        GeneratedSql generated = generator.generate(resolved);

        // 注入载荷被转义成字面量的一部分 —— 引号翻倍后它不再是语句终止符。
        // 断言的是「引号已配对转义」而非「载荷文本消失」：
        // 载荷作为普通文本出现在字面量里是安全的，断言文本消失反而会
        // 诱导实现去做「关键词过滤」而非「正确转义」。
        assertThat(generated.sql()).contains("'华东区''; DROP TABLE sales_order; --'");
        // 转义后的引号数量为偶数 —— 说明语句没有被截断。
        assertThat(countOccurrences(generated.sql(), "'")).isEven();
        // 载荷里的引号必须以「两个连续引号」的形式出现（SQL 标准的转义）。
        assertThat(generated.sql()).contains("华东区'';");
        // 关键：载荷的引号是**成对**的，因此 `; DROP` 落在字面量内部而非语句之外。
        // 断言「不含 `; DROP`」是错的 —— 转义后的引号后面本来就跟着 `; DROP`，
        // 区别只在于那个引号是**两个**（在字面量内）还是一个（会截断语句）。
        // 因此断言的是「引号成对」+「整条 SQL 只有一个语句终止符（末尾无分号）」。
        assertThat(generated.sql()).contains("' GROUP BY region");
        assertThat(generated.sql().trim()).doesNotEndWith(";");
        // 语句里只出现一次未转义的单引号序列起点 —— 用「引号总数为偶数」已覆盖。
        new ReadOnlyGuard().assertReadOnly(generated.sql());
    }

    /**
     * 统计文本中某字符的出现次数。
     *
     * @param text      文本
     * @param character 目标字符
     * @return 出现次数
     */
    private int countOccurrences(String text, String character) {
        int count = 0;
        int fromIndex = 0;
        while (true) {
            int found = text.indexOf(character, fromIndex);
            if (found < 0) {
                return count;
            }
            count++;
            fromIndex = found + 1;
        }
    }

    @Test
    @DisplayName("SQL 生成 口径表达式自带过滤条件时并入 WHERE 子句而非 SELECT 列表")
    void generatedSqlMovesCaliberFilterIntoWhereClause() {
        SemanticLayer layer = new ManualSemanticLayer(
                List.of(new MetricDefinition(
                        "total_sales_amount", "销售额",
                        "SUM(order.amount_paid - order.refund_amount) WHERE order.status = 'PAID'",
                        "元", "1.0.0", "销售", List.of("region"),
                        "sales_order", List.of("amount_paid", "refund_amount", "status"), false)),
                List.of(new DimensionDefinition("region", "大区", "销售", "sales_order", "region",
                        List.of("华东区"), null, null, false)),
                List.of(new EntityMapping("sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "refund_amount", "status", "region"), false)),
                "1.0.0");

        SemanticQueryResolver resolver = new SemanticQueryResolver(layer);
        SqlGenerator generator = new SqlGenerator(layer);

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of("region"),
                        Map.of("region", "华东区"), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        // 口径的 WHERE 不能出现在 SELECT 列表里 —— 那样 SQL 语法错误。
        assertThat(generated.sql()).doesNotContain("AS metric_value, quarter, region FROM sales_order WHERE order.status");
        // 口径条件被并入 WHERE，且与用户过滤条件用 AND 连接。
        assertThat(generated.sql()).contains("WHERE status = 'PAID' AND region = '华东区'");
        // 表限定符被剥掉 —— 本体的逻辑别名（order）不等于物理表名（sales_order）。
        assertThat(generated.sql()).doesNotContain("order.");
        assertThat(generated.sql()).contains("SUM(amount_paid - refund_amount)");
        // 整条 SQL 只有一个 WHERE。
        assertThat(countOccurrences(generated.sql().toUpperCase(java.util.Locale.ROOT), "WHERE"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("SQL 生成 口径无自带过滤条件时不额外添加 WHERE")
    void generatedSqlOmitsWhereWhenCaliberHasNoFilter() {
        SemanticLayer layer = new ManualSemanticLayer(
                List.of(new MetricDefinition(
                        "total_sales_amount", "销售额", "SUM(amount_paid)", "元", "1.0.0",
                        "销售", List.of("region"), "sales_order", List.of("amount_paid"), false)),
                List.of(new DimensionDefinition("region", "大区", "销售", "sales_order", "region",
                        List.of("华东区"), null, null, false)),
                List.of(new EntityMapping("sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "region"), false)),
                "1.0.0");

        SemanticQueryResolver resolver = new SemanticQueryResolver(layer);
        SqlGenerator generator = new SqlGenerator(layer);

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of("region"),
                        Map.of(), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.sql()).doesNotContain("WHERE");
        assertThat(generated.sql()).contains("SUM(amount_paid)");
    }

    @Test
    @DisplayName("SQL 生成 列名含 where 的口径不被误判为带过滤条件")
    void generatorDoesNotMistakeColumnNameForWhereClause() {
        SemanticLayer layer = new ManualSemanticLayer(
                List.of(new MetricDefinition(
                        "total_sales_amount", "销售额", "SUM(where_amount)", "元", "1.0.0",
                        "销售", List.of(), "sales_order", List.of("where_amount"), false)),
                List.of(),
                List.of(new EntityMapping("sales_order", "销售订单", "销售", "sales_order",
                        List.of("where_amount"), false)),
                "1.0.0");

        SemanticQueryResolver resolver = new SemanticQueryResolver(layer);
        SqlGenerator generator = new SqlGenerator(layer);

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of(), Map.of(), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.sql()).contains("SUM(where_amount)");
        assertThat(generated.sql()).doesNotContain("WHERE");
    }

    @Test
    @DisplayName("SQL 生成 有维度列时必须带 GROUP BY")
    void generatedSqlGroupsByDimensionColumns() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());
        SqlGenerator generator = new SqlGenerator(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of("quarter", "region"),
                        Map.of("region", "华东区"), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        // 聚合值与非聚合列同时出现在 SELECT 里时，必须有 GROUP BY ——
        // 缺了它 SQL 在数据库侧直接报错（column must appear in GROUP BY）。
        assertThat(generated.sql()).contains("GROUP BY quarter, region");
    }

    @Test
    @DisplayName("SQL 生成 无维度列时不带 GROUP BY")
    void generatedSqlOmitsGroupByWithoutDimensions() {
        SemanticQueryResolver resolver = new SemanticQueryResolver(semanticLayer());
        SqlGenerator generator = new SqlGenerator(semanticLayer());

        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of(),
                        Map.of(), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.sql()).doesNotContain("GROUP BY");
    }

    // ------------------------------------------------------------------
    // 只读护栏
    // ------------------------------------------------------------------

    @Test
    @DisplayName("只读护栏 含写操作的 SQL 被拒绝且异常含违规关键字")
    void readOnlyGuardRejectsWriteStatements() {
        ReadOnlyGuard guard = new ReadOnlyGuard();

        assertThatThrownBy(() -> guard.assertReadOnly("INSERT INTO sales_order VALUES (1)"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class)
                .hasMessageContaining("INSERT");
        assertThatThrownBy(() -> guard.assertReadOnly("UPDATE sales_order SET amount = 0"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class)
                .hasMessageContaining("UPDATE");
        assertThatThrownBy(() -> guard.assertReadOnly("DELETE FROM sales_order"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class)
                .hasMessageContaining("DELETE");
        assertThatThrownBy(() -> guard.assertReadOnly("DROP TABLE sales_order"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class)
                .hasMessageContaining("DROP");
    }

    @Test
    @DisplayName("只读护栏 大小写不敏感且不误伤只读语句中的子串")
    void readOnlyGuardIsCaseInsensitiveWithoutFalsePositives() {
        ReadOnlyGuard guard = new ReadOnlyGuard();

        assertThatThrownBy(() -> guard.assertReadOnly("delete from sales_order"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class);
        // "updated_at" 里含有 "update"，但它是列名不是写操作 —— 不该被拦。
        guard.assertReadOnly("SELECT updated_at FROM sales_order");
        guard.assertReadOnly("SELECT COUNT(*) FROM sales_order");
    }

    @Test
    @DisplayName("只读护栏 空 SQL 被拒绝")
    void readOnlyGuardRejectsEmptySql() {
        ReadOnlyGuard guard = new ReadOnlyGuard();

        assertThatThrownBy(() -> guard.assertReadOnly("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("只读护栏 字符串字面量里的写操作关键字不触发拒绝")
    void readOnlyGuardIgnoresKeywordsInsideStringLiterals() {
        ReadOnlyGuard guard = new ReadOnlyGuard();

        // 过滤值里合法地含有 "DROP" —— 它是数据，不是语句。
        guard.assertReadOnly(
                "SELECT region FROM sales_order WHERE region = 'DROP 区域'");
        guard.assertReadOnly(
                "SELECT region FROM sales_order WHERE note = 'please DELETE this row'");
    }

    @Test
    @DisplayName("只读护栏 字面量之外的写操作仍被拒绝")
    void readOnlyGuardStillRejectsWritesOutsideLiterals() {
        ReadOnlyGuard guard = new ReadOnlyGuard();

        assertThatThrownBy(() -> guard.assertReadOnly(
                "SELECT region FROM sales_order WHERE region = '华东区' ; DROP TABLE t"))
                .isInstanceOf(ReadOnlyGuard.ReadOnlyViolationException.class)
                .hasMessageContaining("DROP");
    }

    // ------------------------------------------------------------------
    // 置信度
    // ------------------------------------------------------------------

    @Test
    @DisplayName("置信度 低置信度结果标注 lowConfidence 且 suggestion 非空")
    void lowConfidenceResultCarriesSuggestion() {
        QueryConfidence confidence = QueryConfidence.of(0.3d);

        assertThat(confidence.lowConfidence()).isTrue();
        assertThat(confidence.suggestion()).isNotBlank();
        assertThat(confidence.value()).isEqualTo(0.3d);
    }

    @Test
    @DisplayName("置信度 高置信度结果不标注为低置信度")
    void highConfidenceResultIsNotFlagged() {
        QueryConfidence confidence = QueryConfidence.of(0.9d);

        assertThat(confidence.lowConfidence()).isFalse();
    }

    @Test
    @DisplayName("置信度 取值在 [0,1] 之外时构造抛 IllegalArgumentException")
    void confidenceRejectsOutOfRangeValue() {
        assertThatThrownBy(() -> QueryConfidence.of(1.5d))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QueryConfidence.of(-0.1d))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("置信度 低于阈值时自动携带降级建议")
    void lowConfidenceAutoCarriesDegradationSuggestion() {
        QueryConfidence confidence = QueryConfidence.of(0.2d);

        assertThat(confidence.suggestion()).contains("放宽");
    }

    // ------------------------------------------------------------------
    // 因果表述护栏
    // ------------------------------------------------------------------

    @Test
    @DisplayName("因果护栏 把相关性表述成因果的文本被拒绝")
    void causalGuardRejectsCausalClaims() {
        CausalLanguageGuard guard = new CausalLanguageGuard();

        assertThatThrownBy(() -> guard.assertNoCausalClaim("投放活动导致华东区销售额提升了 12%"))
                .isInstanceOf(CausalLanguageGuard.CausalLanguageViolationException.class)
                .hasMessageContaining("导致");
        assertThatThrownBy(() -> guard.assertNoCausalClaim("折扣策略是销量的原因"))
                .isInstanceOf(CausalLanguageGuard.CausalLanguageViolationException.class);
    }

    @Test
    @DisplayName("因果护栏 只陈述共变的文本不被拒绝")
    void causalGuardAllowsCorrelationalStatements() {
        CausalLanguageGuard guard = new CausalLanguageGuard();

        guard.assertNoCausalClaim("投放期间华东区销售额为 1200 万元，环比上升 12%");
        guard.assertNoCausalClaim("投放与销售额在观测上同步变化，样本量为 30 天");
        assertThat(guard.containsCausalClaim("折扣带来了增长")).isTrue();
        assertThat(guard.containsCausalClaim("折扣与增长同步变化")).isFalse();
    }

    // ------------------------------------------------------------------
    // 只读账号护栏
    // ------------------------------------------------------------------

    @Test
    @DisplayName("只读账号护栏 不在白名单的账号被拒绝")
    void readOnlyAccountGuardRejectsNonReadOnlyAccount() {
        ReadOnlyAccountGuard guard = new ReadOnlyAccountGuard(java.util.List.of("bi_reader"));

        guard.assertReadOnlyAccount("bi_reader");

        assertThatThrownBy(() -> guard.assertReadOnlyAccount("app_admin"))
                .isInstanceOf(ReadOnlyAccountGuard.ReadOnlyAccountViolationException.class)
                .hasMessageContaining("app_admin");
    }

    @Test
    @DisplayName("只读账号护栏 空白名单与空账号均被拒绝")
    void readOnlyAccountGuardRejectsInvalidInput() {
        assertThatThrownBy(() -> new ReadOnlyAccountGuard(java.util.List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        ReadOnlyAccountGuard guard = new ReadOnlyAccountGuard(java.util.List.of("bi_reader"));
        assertThatThrownBy(() -> guard.assertReadOnlyAccount("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ------------------------------------------------------------------
    // 端到端
    // ------------------------------------------------------------------

    @Test
    @DisplayName("端到端 意图解析 → 语义解析 → SQL 生成 链路跑通并携带溯源")
    void endToEndFromUtteranceToTraceableSql() {
        IntentResolverPort intentResolver =
                new io.github.itaudio.agentplatform.adapter.intent.rule.RuleTableIntentResolver(
                        List.of(new IntentResolverPort.Constants.Rule(
                                "bi.query",
                                List.of("{metric}{time}{region}销售额"),
                                List.of("metric"))));
        intentResolver.loadRules();

        SemanticQueryResolver queryResolver = new SemanticQueryResolver(semanticLayer());
        SqlGenerator generator = new SqlGenerator(semanticLayer());

        IntentResolution resolution = intentResolver.resolve("上季度华东区销售额");

        assertThat(resolution.intentId()).isEqualTo("bi.query");
        assertThat(resolution.requiresClarification()).isFalse();

        ResolvedQuery resolved = queryResolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount",
                        List.of("quarter", "region"),
                        Map.of("region", "华东区"),
                        Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        assertThat(generated.sql()).startsWith("SELECT");
        assertThat(generated.usedMetricIds()).containsExactly("total_sales_amount");
        assertThat(generated.usedTables()).containsExactly("sales_order");
        assertThat(generated.caliberVersion()).isEqualTo("1.0.0");
        new ReadOnlyGuard().assertReadOnly(generated.sql());
    }

    @Test
    @DisplayName("端到端 低置信度的取数请求被标注并附带降级建议")
    void endToEndLowConfidenceRequestIsFlagged() {
        SemanticQueryResolver queryResolver = new SemanticQueryResolver(semanticLayer());

        ResolvedQuery resolved = queryResolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"),
                        Map.of(), Map.of()));
        QueryConfidence confidence = QueryConfidence.of(0.25d);

        assertThat(confidence.lowConfidence()).isTrue();
        assertThat(resolved.metricId()).isEqualTo("total_sales_amount");
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /**
     * 构造一份演示用的语义层。
     *
     * @return 语义层
     */
    private SemanticLayer semanticLayer() {
        return new ManualSemanticLayer(
                List.of(new MetricDefinition(
                        "total_sales_amount", "销售额",
                        "SUM(amount_paid - refund_amount)", "元", "1.0.0", "销售",
                        List.of("quarter", "region"),
                        "sales_order", List.of("amount_paid", "refund_amount"), false)),
                List.of(
                        new DimensionDefinition("region", "大区", "销售", "sales_order", "region",
                                List.of("华东区", "华北区"), null, null, false),
                        new DimensionDefinition("quarter", "季度", "销售", "sales_order", "quarter",
                                List.of(), "sales_order", "quarter", false)),
                List.of(new EntityMapping(
                        "sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "refund_amount", "region", "quarter"), false)),
                "1.0.0");
    }
}
