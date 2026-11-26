package io.github.itaudio.agentplatform.bi.ontology;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.EntityMapping;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.ValidationIssue;
import io.github.itaudio.agentplatform.bi.semantic.ValidationResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * BI 本体校验器 —— 校验 BI 领域的业务完整性。
 *
 * <p><b>四条业务规则</b>（spec 明确要求）：
 * <ol>
 *   <li>指标必须绑定口径表达式；</li>
 *   <li>维度值域必须可枚举或绑定来源表；</li>
 *   <li>实体映射必须指向存在的物理表与字段；</li>
 *   <li>指标依赖的维度必须属于同一主题域。</li>
 * </ol>
 *
 * <p><b>为什么「一次性报告全部问题」</b>：
 * 手写 YAML 的作者最痛的是「跑一次看一个错」。
 * 全部问题聚合在一份报告里，作者一轮改完。
 *
 * <p><b>为什么规则 3 需要「已知的物理表清单」</b>：
 * 「实体映射指向存在的物理表与字段」中的「存在」是相对于某个数据源的。
 * 校验器若不知道有哪些表，就只能检查「非空」——
 * 那条规则就退化成了格式检查。
 * 因此校验器接受一份<b>已知的表与字段清单</b>作为输入；
 * 清单从数据源探测得来（见 {@code PhysicalCatalog}）。
 */
public final class BiOntologyValidator {

    /**
     * 校验本体。
     *
     * @param ontology 本体快照；不可为 {@code null}
     * @param catalog  已知的物理表与字段清单；不可为 {@code null}
     * @return 聚合了全部失败项的校验结果
     */
    public ValidationResult validate(BiOntology ontology, PhysicalCatalog catalog) {
        List<ValidationIssue> issues = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, String> dimensionDomains = ontology.dimensionDomains();

        checkMetricCaliber(ontology, issues);
        checkDimensionValueDomain(ontology, catalog, issues);
        checkEntityPhysicalTargets(ontology, catalog, issues);
        checkMetricDomainCoherence(ontology, dimensionDomains, issues);
        checkDimensionReferences(ontology, dimensionDomains, issues, warnings);

        return new ValidationResult(issues, warnings);
    }

    /**
     * 规则 1：指标必须绑定口径表达式。
     *
     * <p>口径缺失在加载期已被拦下（构造器要求非空），
     * 但本体可能通过其他路径构造 —— 此处仍做一次防御性检查，
     * 确保「指标无口径」在任何来源下都进不了语义层。
     *
     * @param ontology 本体快照
     * @param issues   问题收集容器
     */
    private void checkMetricCaliber(BiOntology ontology, List<ValidationIssue> issues) {
        for (MetricDefinition metric : ontology.metrics().values()) {
            if (metric.expression() == null || metric.expression().isBlank()) {
                issues.add(new ValidationIssue(
                        sourcePath(ontology, metric.metricId()),
                        ontology.lineOfMetric(metric.metricId()),
                        metric.metricId(),
                        "指标缺少口径表达式，不得进入语义层"));
            }
        }
    }

    /**
     * 规则 2：维度值域必须可枚举或绑定来源表。
     *
     * @param ontology 本体快照
     * @param catalog  物理表与字段清单
     * @param issues   问题收集容器
     */
    private void checkDimensionValueDomain(
            BiOntology ontology, PhysicalCatalog catalog, List<ValidationIssue> issues) {
        for (DimensionDefinition dimension : ontology.dimensions().values()) {
            DimensionDefinition.ValueDomainSource source = dimension.valueDomainSource();
            if (source == DimensionDefinition.ValueDomainSource.NONE) {
                issues.add(new ValidationIssue(
                        sourcePath(ontology, dimension.dimensionId()),
                        ontology.lineOfDimension(dimension.dimensionId()),
                        dimension.dimensionId(),
                        "维度的值域既不可枚举也未绑定来源表"));
                continue;
            }
            if (source == DimensionDefinition.ValueDomainSource.BOTH) {
                issues.add(new ValidationIssue(
                        sourcePath(ontology, dimension.dimensionId()),
                        ontology.lineOfDimension(dimension.dimensionId()),
                        dimension.dimensionId(),
                        "维度同时枚举了值域并绑定了来源表，两者必须择一"));
                continue;
            }
            if (source == DimensionDefinition.ValueDomainSource.BOUND_TO_TABLE
                    && !catalog.hasTable(dimension.valueDomainTable())) {
                issues.add(new ValidationIssue(
                        sourcePath(ontology, dimension.dimensionId()),
                        ontology.lineOfDimension(dimension.dimensionId()),
                        dimension.dimensionId(),
                        "维度的值域来源表不存在: " + dimension.valueDomainTable()));
            }
        }
    }

    /**
     * 规则 3：实体映射必须指向存在的物理表与字段。
     *
     * @param ontology 本体快照
     * @param catalog  物理表与字段清单
     * @param issues   问题收集容器
     */
    private void checkEntityPhysicalTargets(
            BiOntology ontology, PhysicalCatalog catalog, List<ValidationIssue> issues) {
        for (EntityMapping entity : ontology.entities().values()) {
            if (!catalog.hasTable(entity.sourceTable())) {
                issues.add(new ValidationIssue(
                        sourcePath(ontology, entity.entityId()),
                        ontology.lineOfEntity(entity.entityId()),
                        entity.entityId(),
                        "实体映射指向不存在的物理表: " + entity.sourceTable()));
                continue;
            }
            for (String field : entity.sourceFields()) {
                if (!catalog.hasColumn(entity.sourceTable(), field)) {
                    issues.add(new ValidationIssue(
                            sourcePath(ontology, entity.entityId()),
                            ontology.lineOfEntity(entity.entityId()),
                            entity.entityId(),
                            "实体映射指向不存在的字段: "
                                    + entity.sourceTable()
                                    + "."
                                    + field));
                }
            }
        }
    }

    /**
     * 规则 4：指标依赖的维度必须属于同一主题域。
     *
     * <p>跨主题域依赖在业务上是错的：
     * 「华东区销售额」若依赖「客户等级」而两者不同域，
     * 那么「销售额」的口径里就混进了另一个业务域的切分 ——
     * 业务方看到的结果无法解释。
     *
     * @param ontology         本体快照
     * @param dimensionDomains 维度 → 主题域映射
     * @param issues           问题收集容器
     */
    private void checkMetricDomainCoherence(
            BiOntology ontology,
            Map<String, String> dimensionDomains,
            List<ValidationIssue> issues) {
        for (MetricDefinition metric : ontology.metrics().values()) {
            for (String dimensionId : metric.dimensionIds()) {
                String dimensionDomain = dimensionDomains.get(dimensionId);
                if (dimensionDomain == null) {
                    // 未登记的维度由「指标维度引用完整性」检查报告，此处不重复报错。
                    continue;
                }
                if (!dimensionDomain.equals(metric.subjectDomain())) {
                    issues.add(new ValidationIssue(
                            sourcePath(ontology, metric.metricId()),
                            ontology.lineOfMetric(metric.metricId()),
                            metric.metricId(),
                            "指标依赖了跨主题域的维度: "
                                    + dimensionId
                                    + "（指标主题域 "
                                    + metric.subjectDomain()
                                    + "，维度主题域 "
                                    + dimensionDomain
                                    + "）"));
                }
            }
        }
    }

    /**
     * 附加检查：指标依赖的维度必须已登记。
     *
     * <p>这不是 spec 列出的四条规则之一，但缺了它，
     * 「指标依赖了不存在的维度」会一路漂到取数阶段才暴露。
     *
     * @param ontology         本体快照
     * @param dimensionDomains 维度 → 主题域映射
     * @param issues           问题收集容器
     * @param warnings         提示收集容器
     */
    private void checkDimensionReferences(
            BiOntology ontology,
            Map<String, String> dimensionDomains,
            List<ValidationIssue> issues,
            List<String> warnings) {
        for (MetricDefinition metric : ontology.metrics().values()) {
            for (String dimensionId : metric.dimensionIds()) {
                if (!dimensionDomains.containsKey(dimensionId)) {
                    issues.add(new ValidationIssue(
                            sourcePath(ontology, metric.metricId()),
                            ontology.lineOfMetric(metric.metricId()),
                            metric.metricId(),
                            "指标依赖了未登记的维度: " + dimensionId));
                }
            }
        }
        for (Map.Entry<String, DimensionDefinition> entry : ontology.dimensions().entrySet()) {
            if (entry.getValue().deprecated()) {
                warnings.add("维度 " + entry.getKey() + " 已标记废弃，不会出现在生成的 SQL 中");
            }
        }
        for (Map.Entry<String, MetricDefinition> entry : ontology.metrics().entrySet()) {
            if (entry.getValue().deprecated()) {
                warnings.add("指标 " + entry.getKey() + " 已标记废弃，不会出现在生成的 SQL 中");
            }
        }
    }

    /**
     * 取某定义标识的源文件路径。
     *
     * @param ontology 本体快照
     * @param id       定义标识
     * @return 源文件相对路径；未登记时返回占位路径
     */
    private String sourcePath(BiOntology ontology, String id) {
        String source = ontology.sources().get(id);
        return source == null ? "<未知来源>" : source;
    }

    /**
     * 物理表与字段的已知清单。
     *
     * <p>校验「实体映射指向存在的物理表与字段」需要知道数据源里实际有什么。
     * 这份清单由数据源探测提供；探测不到时，调用方可以传入
     * {@link #acceptingAll()} —— 那时该规则退化为「非空检查」，
     * 这一点必须由调用方知情（{@link #isAuthoritative()} 可查询）。
     */
    public record PhysicalCatalog(Map<String, List<String>> tables, boolean authoritative) {

        /**
         * 构造清单。
         *
         * @param tables        表名 → 列名列表
         * @param authoritative 该清单是否来自真实探测
         */
        public PhysicalCatalog {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : tables.entrySet()) {
                copy.put(entry.getKey(), List.copyOf(entry.getValue()));
            }
            tables = Map.copyOf(copy);
        }

        /**
         * 构造一份「接受一切」的清单。
         *
         * <p><b>用途</b>：数据源不可用时的降级路径 ——
         * 此时无法校验物理目标是否存在，但其余三条规则仍要生效。
         *
         * @return 接受一切的清单
         */
        public static PhysicalCatalog acceptingAll() {
            return new PhysicalCatalog(Map.of(), false);
        }

        /**
         * 判断某表是否存在。
         *
         * @param table 表名
         * @return 存在或清单非权威时为 {@code true}
         */
        public boolean hasTable(String table) {
            if (!authoritative) {
                return true;
            }
            return tables.containsKey(table);
        }

        /**
         * 判断某表某字段是否存在。
         *
         * @param table  表名
         * @param column 列名
         * @return 存在或清单非权威时为 {@code true}
         */
        public boolean hasColumn(String table, String column) {
            if (!authoritative) {
                return true;
            }
            List<String> columns = tables.get(table);
            return columns != null && columns.contains(column);
        }
    }
}
