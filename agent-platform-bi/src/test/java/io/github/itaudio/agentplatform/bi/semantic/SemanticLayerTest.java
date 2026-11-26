package io.github.itaudio.agentplatform.bi.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.bi.ontology.BiOntology;
import io.github.itaudio.agentplatform.bi.ontology.BiOntologyLoader;
import io.github.itaudio.agentplatform.bi.ontology.BiOntologyValidator;
import io.github.itaudio.agentplatform.bi.ontology.OntologyLoadException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 语义层契约测试 —— 覆盖本体加载、BI 业务完整性校验、手工与本体两条实现的一致性。
 *
 * <p><b>本类的核心断言是「反向抽取路径可行」</b>：
 * 手工实现（阶段一）与本体生成实现（阶段三）必须对同一组问题给出同一组答案。
 * 这条断言不成立，「本体驱动语义层」就只是一句口号。
 */
class SemanticLayerTest {

    /** 临时目录 —— 测试用的本体写在这里。 */
    @TempDir
    private Path temporaryDirectory;

    // ------------------------------------------------------------------
    // 阶段一：手工实现
    // ------------------------------------------------------------------

    @Test
    @DisplayName("手工语义层 废弃定义不进入可用集合")
    void manualSemanticLayerExcludesDeprecatedDefinitions() {
        ManualSemanticLayer layer = new ManualSemanticLayer(
                List.of(
                        metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                                List.of("region"), false),
                        metric("gross_sales_amount", "毛销售额", "SUM(amount_paid)", "销售",
                                List.of(), true)),
                List.of(
                        dimension("region", "大区", "销售", List.of("华东区"), false),
                        dimension("legacy_channel", "旧渠道", "销售", List.of(), true)),
                List.of(entity("sales_order", "销售订单", "销售", false)),
                "1.0.0");

        assertThat(layer.metric("total_sales_amount")).isPresent();
        assertThat(layer.metric("gross_sales_amount")).isEmpty();
        assertThat(layer.dimensionsOf("销售")).extracting(DimensionDefinition::dimensionId)
                .containsExactly("region");
        assertThat(layer.availableMetrics()).hasSize(1);
        assertThat(layer.availableDimensions()).hasSize(1);
    }

    @Test
    @DisplayName("手工语义层 物理表解析去重且保持首次出现顺序")
    void manualSemanticLayerResolvesPhysicalTables() {
        ManualSemanticLayer layer = new ManualSemanticLayer(
                List.of(),
                List.of(
                        dimension("region", "大区", "销售", List.of(), false),
                        dimension("quarter", "季度", "销售", List.of(), false)),
                List.of(),
                "1.0.0");

        assertThat(layer.resolvePhysicalTables(List.of("region", "quarter")))
                .containsExactly("sales_order");
        assertThat(layer.resolvePhysicalTables(List.of("unknown_dimension"))).isEmpty();
    }

    // ------------------------------------------------------------------
    // 本体加载
    // ------------------------------------------------------------------

    @Test
    @DisplayName("本体加载 未知字段报错含字段名、文件路径与行号")
    void loaderRejectsUnknownFieldWithLocation() {
        Path ontologyDir = writeOntology(
                "metrics:\n"
                        + "  - id: total_sales_amount\n"
                        + "    name: 销售额\n"
                        + "    expression: SUM(amount_paid)\n"
                        + "    unit: 元\n"
                        + "    version: 1.0.0\n"
                        + "    subjectDomain: 销售\n"
                        + "    sourceTable: sales_order\n"
                        + "    sourceFields: [amount_paid]\n"
                        + "    expressionn: SUM(amount_paid)\n");

        assertThatThrownBy(() -> new BiOntologyLoader().load(ontologyDir))
                .isInstanceOf(OntologyLoadException.class)
                .hasMessageContaining("expressionn")
                .hasMessageContaining("metrics/sales.yaml")
                .hasMessageContaining(":10");
    }

    @Test
    @DisplayName("本体加载 指标缺少口径表达式即失败")
    void loaderRejectsMetricWithoutCaliber() {
        Path ontologyDir = writeOntology(
                "metrics:\n"
                        + "  - id: total_sales_amount\n"
                        + "    name: 销售额\n"
                        + "    unit: 元\n"
                        + "    version: 1.0.0\n"
                        + "    subjectDomain: 销售\n"
                        + "    sourceTable: sales_order\n"
                        + "    sourceFields: [amount_paid]\n");

        assertThatThrownBy(() -> new BiOntologyLoader().load(ontologyDir))
                .isInstanceOf(OntologyLoadException.class)
                .hasMessageContaining("expression");
    }

    @Test
    @DisplayName("本体加载 指标 id 重复即失败")
    void loaderRejectsDuplicateMetricId() {
        Path ontologyDir = writeOntology(
                "metrics:\n"
                        + "  - id: total_sales_amount\n"
                        + "    name: 销售额\n"
                        + "    expression: SUM(amount_paid)\n"
                        + "    version: 1.0.0\n"
                        + "    subjectDomain: 销售\n"
                        + "    sourceTable: sales_order\n"
                        + "    sourceFields: [amount_paid]\n"
                        + "  - id: total_sales_amount\n"
                        + "    name: 销售额（重复）\n"
                        + "    expression: SUM(amount_paid)\n"
                        + "    version: 1.0.0\n"
                        + "    subjectDomain: 销售\n"
                        + "    sourceTable: sales_order\n"
                        + "    sourceFields: [amount_paid]\n");

        assertThatThrownBy(() -> new BiOntologyLoader().load(ontologyDir))
                .isInstanceOf(OntologyLoadException.class)
                .hasMessageContaining("重复");
    }

    // ------------------------------------------------------------------
    // BI 业务完整性校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("BI 校验 维度既不可枚举也未绑定来源表即失败")
    void validatorRejectsDimensionWithoutValueDomain() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimensionWithoutValueDomain("region", "大区", "销售")),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                BiOntologyValidator.PhysicalCatalog.acceptingAll());

        assertThat(result.valid()).isFalse();
        assertThat(result.issues())
                .anySatisfy(issue -> {
                    assertThat(issue.subject()).isEqualTo("region");
                    assertThat(issue.message()).contains("值域");
                });
    }

    @Test
    @DisplayName("BI 校验 实体映射指向不存在的物理表即失败")
    void validatorRejectsEntityPointingToUnknownTable() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of(), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entityPointingToUnknownTable("missing_table", "销售订单", "销售")));

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                new BiOntologyValidator.PhysicalCatalog(
                        Map.of("sales_order", List.of("amount_paid")), true));

        assertThat(result.valid()).isFalse();
        assertThat(result.issues())
                .anySatisfy(issue -> {
                    assertThat(issue.subject()).isEqualTo("missing_table");
                    assertThat(issue.message()).contains("不存在的物理表");
                    assertThat(issue.filePath()).contains("entity.yaml");
                });
    }

    @Test
    @DisplayName("BI 校验 实体映射指向不存在的字段即失败")
    void validatorRejectsEntityPointingToUnknownColumn() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of(), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(new EntityMapping(
                        "sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "missing_column"), false)));

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                new BiOntologyValidator.PhysicalCatalog(
                        Map.of("sales_order", List.of("amount_paid")), true));

        assertThat(result.valid()).isFalse();
        assertThat(result.issues())
                .anySatisfy(issue -> {
                    assertThat(issue.subject()).isEqualTo("sales_order");
                    assertThat(issue.message()).contains("missing_column");
                });
    }

    @Test
    @DisplayName("BI 校验 指标依赖跨主题域的维度即失败")
    void validatorRejectsCrossDomainDimensionDependency() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("customer_level"), false)),
                List.of(dimension("customer_level", "客户等级", "客户", List.of("VIP"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                BiOntologyValidator.PhysicalCatalog.acceptingAll());

        assertThat(result.valid()).isFalse();
        assertThat(result.issues())
                .anySatisfy(issue -> {
                    assertThat(issue.subject()).isEqualTo("total_sales_amount");
                    assertThat(issue.message()).contains("跨主题域");
                    assertThat(issue.message()).contains("客户");
                });
    }

    @Test
    @DisplayName("BI 校验 一次性报告全部问题而不是首个即中断")
    void validatorReportsAllIssuesAtOnce() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("customer_level"), false)),
                List.of(
                        dimensionWithoutValueDomain("region", "大区", "销售"),
                        dimensionWithoutValueDomain("customer_level", "客户等级", "客户")),
                List.of(entityPointingToUnknownTable("missing_table", "销售订单", "销售")));

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                new BiOntologyValidator.PhysicalCatalog(
                        Map.of("sales_order", List.of("amount_paid")), true));

        assertThat(result.issues()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(result.describe()).contains("本体校验失败");
    }

    // ------------------------------------------------------------------
    // 阶段三/四：本体生成与差异归因
    // ------------------------------------------------------------------

    @Test
    @DisplayName("本体生成语义层 与手工实现在同一组问题上行为一致")
    void ontologySemanticLayerMatchesManualImplementation() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        OntologySemanticLayer generated = new OntologySemanticLayer(ontology);
        ManualSemanticLayer manual = new ManualSemanticLayer(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)),
                ontology.version());

        assertThat(generated.metric("total_sales_amount")).isPresent();
        assertThat(generated.metric("total_sales_amount").orElseThrow())
                .isEqualTo(manual.metric("total_sales_amount").orElseThrow());
        assertThat(generated.dimensionsOf("销售")).isEqualTo(manual.dimensionsOf("销售"));
        assertThat(generated.resolvePhysicalTables(List.of("region")))
                .isEqualTo(manual.resolvePhysicalTables(List.of("region")));
        assertThat(generated.entitiesOf("销售")).isEqualTo(manual.entitiesOf("销售"));
        assertThat(generated.caliberVersion()).isEqualTo(manual.caliberVersion());
    }

    @Test
    @DisplayName("差异检测 一致的两个语义层返回空差异")
    void diffReportsNoDifferenceForEquivalentLayers() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        OntologySemanticLayer generated = new OntologySemanticLayer(ontology);
        ManualSemanticLayer manual = new ManualSemanticLayer(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)),
                ontology.version());

        assertThat(new SemanticLayerDiff().diff(manual, generated)).isEmpty();
    }

    @Test
    @DisplayName("差异检测 口径不同的语义层被逐条列出并归因")
    void diffAttributesCaliberDifference() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        OntologySemanticLayer generated = new OntologySemanticLayer(ontology);
        ManualSemanticLayer manual = new ManualSemanticLayer(
                List.of(metric("total_sales_amount", "销售额", "SUM(gross_amount)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)),
                ontology.version());

        List<SemanticLayerDiff.Difference> differences =
                new SemanticLayerDiff().diff(manual, generated);

        assertThat(differences).isNotEmpty();
        assertThat(differences)
                .anySatisfy(difference -> {
                    assertThat(difference.kind())
                            .isEqualTo(SemanticLayerDiff.DifferenceKind.METRIC_CALIBER);
                    assertThat(difference.subject()).isEqualTo("total_sales_amount");
                    assertThat(difference.describe()).contains("口径表达式不同");
                });
    }

    @Test
    @DisplayName("差异检测 物理表不同的语义层被归入物理表差异")
    void diffAttributesPhysicalTableDifference() {
        BiOntology ontology = ontologyWith(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(dimension("region", "大区", "销售", List.of("华东区"), false)),
                List.of(entity("sales_order", "销售订单", "销售", false)));

        OntologySemanticLayer generated = new OntologySemanticLayer(ontology);
        ManualSemanticLayer manual = new ManualSemanticLayer(
                List.of(metric("total_sales_amount", "销售额", "SUM(amount_paid)", "销售",
                        List.of("region"), false)),
                List.of(new DimensionDefinition(
                        "region", "大区", "销售", "legacy_order", "region",
                        List.of("华东区"), null, null, false)),
                List.of(entity("sales_order", "销售订单", "销售", false)),
                ontology.version());

        List<SemanticLayerDiff.Difference> differences =
                new SemanticLayerDiff().diff(manual, generated);

        assertThat(differences)
                .anySatisfy(difference -> {
                    assertThat(difference.kind())
                            .isEqualTo(SemanticLayerDiff.DifferenceKind.PHYSICAL_TABLE);
                    assertThat(difference.subject()).isEqualTo("region");
                });
    }

    // ------------------------------------------------------------------
    // 资源本体
    // ------------------------------------------------------------------

    @Test
    @DisplayName("内置本体资源 可加载且通过 BI 校验")
    void bundledOntologyLoadsAndValidates() {
        BiOntology ontology = new BiOntologyLoader().load(Path.of("src/main/resources/ontology"));

        assertThat(ontology.id()).isEqualTo("bi-sales");
        assertThat(ontology.metrics()).containsKey("total_sales_amount");
        assertThat(ontology.dimensions()).containsKeys("region", "quarter");
        assertThat(ontology.entities()).containsKey("sales_order");

        ValidationResult result = new BiOntologyValidator().validate(
                ontology,
                new BiOntologyValidator.PhysicalCatalog(
                        Map.of("sales_order",
                                List.of("amount_paid", "refund_amount", "status", "region",
                                        "quarter", "id", "order_time")),
                        true));
        assertThat(result.valid()).isTrue();
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    /**
     * 写出一份只含指标的本体目录。
     *
     * @param metricsYaml 指标段 YAML
     * @return 本体目录
     */
    private Path writeOntology(String metricsYaml) {
        return writeOntology(metricsYaml, "", "");
    }

    /**
     * 写出一份只含指标与维度的本体目录。
     *
     * @param metricsYaml   指标段 YAML
     * @param dimensionsYaml 维度段 YAML
     * @return 本体目录
     */
    private Path writeOntology(String metricsYaml, String dimensionsYaml) {
        return writeOntology(metricsYaml, dimensionsYaml, "");
    }

    /**
     * 写出一份只含指标与维度的本体目录。
     *
     * @param metricsYaml    指标段 YAML
     * @param dimensionsYaml 维度段 YAML
     * @param entitiesYaml   实体段 YAML
     * @return 本体目录
     */
    private Path writeOntology(String metricsYaml, String dimensionsYaml, String entitiesYaml) {
        Path dir = temporaryDirectory.resolve("ontology-" + System.nanoTime());
        try {
            Files.createDirectories(dir.resolve("metrics"));
            Files.createDirectories(dir.resolve("dimensions"));
            Files.createDirectories(dir.resolve("entities"));
            Files.writeString(
                    dir.resolve("ontology.yaml"),
                    "id: test-ontology\n"
                            + "version: 1.0.0\n"
                            + "subjectDomain: 销售\n"
                            + "metrics:\n  - sales.yaml\n"
                            + "dimensions:\n  - dimension.yaml\n"
                            + "entities:\n  - entity.yaml\n",
                    StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("metrics/sales.yaml"), metricsYaml, StandardCharsets.UTF_8);
            Files.writeString(
                    dir.resolve("dimensions/dimension.yaml"), dimensionsYaml, StandardCharsets.UTF_8);
            Files.writeString(
                    dir.resolve("entities/entity.yaml"),
                    entitiesYaml.isEmpty()
                            ? "entities:\n  - id: sales_order\n"
                                    + "    name: 销售订单\n"
                                    + "    subjectDomain: 销售\n"
                                    + "    sourceTable: sales_order\n"
                                    + "    sourceFields: [amount_paid]\n"
                            : entitiesYaml,
                    StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("测试本体写入失败", exception);
        }
        return dir;
    }

    /**
     * 构造一份本体快照（绕过 YAML，用于聚焦校验规则的用例）。
     *
     * <p><b>源文件路径照常填入</b>：校验报告里的「文件路径」是 spec 明确要求的能力，
     * 用例必须真的走到那条路径，而不是因为没填路径而绕开断言。
     *
     * @param metrics    指标定义
     * @param dimensions 维度定义
     * @param entities   实体映射
     * @return 本体快照
     */
    private BiOntology ontologyWith(
            List<MetricDefinition> metrics,
            List<DimensionDefinition> dimensions,
            List<EntityMapping> entities) {
        java.util.Map<String, MetricDefinition> metricIndex = new java.util.LinkedHashMap<>();
        java.util.Map<String, String> sources = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> metricLines = new java.util.LinkedHashMap<>();
        for (MetricDefinition metric : metrics) {
            metricIndex.put(metric.metricId(), metric);
            sources.put(metric.metricId(), "metrics/sales.yaml");
            metricLines.put(metric.metricId(), 1);
        }
        java.util.Map<String, DimensionDefinition> dimensionIndex = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> dimensionLines = new java.util.LinkedHashMap<>();
        for (DimensionDefinition dimension : dimensions) {
            dimensionIndex.put(dimension.dimensionId(), dimension);
            sources.put(dimension.dimensionId(), "dimensions/dimension.yaml");
            dimensionLines.put(dimension.dimensionId(), 1);
        }
        java.util.Map<String, EntityMapping> entityIndex = new java.util.LinkedHashMap<>();
        java.util.Map<String, Integer> entityLines = new java.util.LinkedHashMap<>();
        for (EntityMapping entity : entities) {
            entityIndex.put(entity.entityId(), entity);
            sources.put(entity.entityId(), "entities/entity.yaml");
            entityLines.put(entity.entityId(), 1);
        }
        return new BiOntology(
                "test-ontology",
                "1.0.0",
                "销售",
                metricIndex,
                dimensionIndex,
                entityIndex,
                sources,
                metricLines,
                dimensionLines,
                entityLines);
    }

    /**
     * 构造一个指标定义。
     *
     * @param metricId    指标标识
     * @param name        指标名
     * @param expression  口径表达式
     * @param domain      主题域
     * @param dimensions  依赖的维度
     * @param deprecated  是否废弃
     * @return 指标定义
     */
    private MetricDefinition metric(
            String metricId,
            String name,
            String expression,
            String domain,
            List<String> dimensions,
            boolean deprecated) {
        return new MetricDefinition(
                metricId, name, expression, "元", "1.0.0", domain, dimensions,
                "sales_order", List.of("amount_paid"), deprecated);
    }

    /**
     * 构造一个维度定义。
     *
     * <p><b>注意</b>：本辅助方法给维度绑定了来源表与来源字段，
     * 因此值域是「绑定来源表」而非「既不可枚举也未绑定」——
     * 要构造后者需直接 new {@link DimensionDefinition}。
     *
     * @param dimensionId 维度标识
     * @param name        维度名
     * @param domain      主题域
     * @param values      可枚举值域
     * @param deprecated  是否废弃
     * @return 维度定义
     */
    private DimensionDefinition dimension(
            String dimensionId,
            String name,
            String domain,
            List<String> values,
            boolean deprecated) {
        return new DimensionDefinition(
                dimensionId, name, domain, "sales_order", "region",
                values, null, null, deprecated);
    }

    /**
     * 构造一个<b>既不可枚举也未绑定来源表</b>的维度定义 —— 非法定义。
     *
     * @param dimensionId 维度标识
     * @param name        维度名
     * @param domain      主题域
     * @return 维度定义
     */
    private DimensionDefinition dimensionWithoutValueDomain(
            String dimensionId, String name, String domain) {
        return new DimensionDefinition(
                dimensionId, name, domain, "sales_order", "region",
                List.of(), null, null, false);
    }

    /**
     * 构造一个实体映射。
     *
     * @param entityId   实体标识
     * @param name       实体名
     * @param domain     主题域
     * @param deprecated 是否废弃
     * @return 实体映射
     */
    private EntityMapping entity(
            String entityId, String name, String domain, boolean deprecated) {
        return new EntityMapping(
                entityId, name, domain, "sales_order", List.of("amount_paid"), deprecated);
    }

    /**
     * 构造一个<b>指向不存在的物理表</b>的实体映射 —— 非法定义。
     *
     * @param entityId 实体标识
     * @param name     实体名
     * @param domain   主题域
     * @return 实体映射
     */
    private EntityMapping entityPointingToUnknownTable(
            String entityId, String name, String domain) {
        return new EntityMapping(
                entityId, name, domain, "missing_table", List.of("amount_paid"), false);
    }
}
