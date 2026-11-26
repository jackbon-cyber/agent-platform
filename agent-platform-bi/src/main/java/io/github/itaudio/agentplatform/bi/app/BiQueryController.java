package io.github.itaudio.agentplatform.bi.app;

import io.github.itaudio.agentplatform.bi.query.GeneratedSql;
import io.github.itaudio.agentplatform.bi.query.QueryConfidence;
import io.github.itaudio.agentplatform.bi.query.ReadOnlyGuard;
import io.github.itaudio.agentplatform.bi.query.ResolvedQuery;
import io.github.itaudio.agentplatform.bi.query.SemanticQueryResolver;
import io.github.itaudio.agentplatform.bi.query.SqlGenerator;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能问数的对外接口。
 *
 * <p><b>为什么 Controller 不碰 Entity 与 SQL</b>：
 * Controller 只做「请求 → DTO → 领域对象 → DTO → 响应」，
 * 语义解析与 SQL 生成全部在 Service 侧完成。
 * 这样换语义层实现时，Controller 一行都不用改 ——
 * 而这正是本示范应用要演示的能力。
 *
 * <p><b>为什么响应里带上溯源</b>：
 * 一个没有溯源的数字是不可验证的。
 * 用户看到「3830 万元」时，必须同时能看到：
 * 用了哪个指标、按哪个口径算的、取自哪张表、哪一版口径定义。
 */
@RestController
@RequestMapping("/api/bi")
public class BiQueryController {

    /** 语义查询解析器。 */
    private final SemanticQueryResolver queryResolver;

    /** SQL 生成器。 */
    private final SqlGenerator sqlGenerator;

    /** 只读护栏。 */
    private final ReadOnlyGuard readOnlyGuard;

    /** 语义层。 */
    private final SemanticLayer semanticLayer;

    /**
     * 以依赖装配控制器。
     *
     * @param queryResolver 语义查询解析器
     * @param sqlGenerator  SQL 生成器
     * @param readOnlyGuard 只读护栏
     * @param semanticLayer 语义层
     */
    public BiQueryController(
            SemanticQueryResolver queryResolver,
            SqlGenerator sqlGenerator,
            ReadOnlyGuard readOnlyGuard,
            SemanticLayer semanticLayer) {
        this.queryResolver = queryResolver;
        this.sqlGenerator = sqlGenerator;
        this.readOnlyGuard = readOnlyGuard;
        this.semanticLayer = semanticLayer;
    }

    /**
     * 取数请求体。
     *
     * @param metricId   指标标识
     * @param dimensions 维度标识清单
     * @param slots      槽位（维度标识 → 取值）
     */
    public record QueryRequest(
            String metricId, List<String> dimensions, Map<String, String> slots) {

        /**
         * 规范化构造：缺省集合补齐为空。
         */
        public QueryRequest {
            dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
            slots = slots == null ? Map.of() : Map.copyOf(slots);
        }
    }

    /**
     * 取数响应体。
     *
     * @param sql             生成的 SQL
     * @param metrics         用到的指标
     * @param dimensions      用到的维度
     * @param tables          用到的物理表
     * @param caliberVersion  口径版本
     * @param confidence      置信度标注
     * @param lowConfidence   是否为低置信度
     * @param suggestion      降级建议
     */
    public record QueryResponse(
            String sql,
            List<String> metrics,
            List<String> dimensions,
            List<String> tables,
            String caliberVersion,
            double confidence,
            boolean lowConfidence,
            String suggestion) {
    }

    /**
     * 执行一次取数。
     *
     * @param request 取数请求
     * @return 取数响应（含溯源与置信度）
     */
    @PostMapping("/query")
    public ResponseEntity<QueryResponse> query(@RequestBody QueryRequest request) {
        ResolvedQuery resolved = queryResolver.resolve(
                new ResolvedQuery.Request(
                        request.metricId(), request.dimensions(), request.slots(), Map.of()));
        GeneratedSql generated = sqlGenerator.generate(resolved);

        // 护栏在生成之后、执行之前 —— 第二道防线。
        // 第一道是「生成器根本不生成写操作」。
        readOnlyGuard.assertReadOnly(generated.sql());

        QueryConfidence confidence = QueryConfidence.of(0.92d);
        return ResponseEntity.ok(new QueryResponse(
                generated.sql(),
                generated.usedMetricIds(),
                generated.usedDimensionIds(),
                generated.usedTables(),
                generated.caliberVersion(),
                confidence.value(),
                confidence.lowConfidence(),
                confidence.suggestion()));
    }

    /**
     * 查看语义层里可用的指标与维度 —— 演示时的自查入口。
     *
     * @return 可用对象清单
     */
    @GetMapping("/catalog")
    public ResponseEntity<Map<String, Object>> catalog() {
        return ResponseEntity.ok(Map.of(
                "caliberVersion", semanticLayer.caliberVersion(),
                "metrics", semanticLayer.availableMetrics().stream()
                        .map(metric -> Map.of(
                                "metricId", metric.metricId(),
                                "name", metric.name(),
                                "expression", metric.expression(),
                                "unit", metric.unit()))
                        .toList(),
                "dimensions", semanticLayer.availableDimensions().stream()
                        .map(dimension -> Map.of(
                                "dimensionId", dimension.dimensionId(),
                                "name", dimension.name(),
                                "sourceField", dimension.sourceField()))
                        .toList()));
    }

    /**
     * 健康检查 —— 与 compose 的 healthcheck 对应。
     *
     * @return 健康状态
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, String>> health() {
        return ResponseEntity.status(HttpStatus.OK)
                .body(Map.of("status", "UP", "caliberVersion", semanticLayer.caliberVersion()));
    }
}
