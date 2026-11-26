package io.github.itaudio.agentplatform.bi.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.bi.query.SemanticQueryResolver;
import io.github.itaudio.agentplatform.bi.query.SqlGenerator;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * BI 应用上下文装配测试。
 *
 * <p><b>为什么要有这个测试</b>：
 * 「本体加载 → 校验 → 语义层 → 解析器 → 生成器」这条装配链，
 * 只要有一环接错，症状是「启动时报一个看不懂的错」或「运行时才发现 bean 缺失」。
 * 这个测试让装配链在<b>构建期</b>就被验证 —— 而不是在演示当天。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BiApplicationContextTest {

    /** 语义层。 */
    @Autowired
    private SemanticLayer semanticLayer;

    /** 语义查询解析器。 */
    @Autowired
    private SemanticQueryResolver queryResolver;

    /** SQL 生成器。 */
    @Autowired
    private SqlGenerator sqlGenerator;

    @Test
    @DisplayName("应用上下文 装配链完整可用")
    void contextLoadsWithCompleteAssembly() {
        assertThat(semanticLayer).isNotNull();
        assertThat(queryResolver).isNotNull();
        assertThat(sqlGenerator).isNotNull();
    }

    @Test
    @DisplayName("应用上下文 内置本体资源加载成功且产出可用语义层")
    void builtinOntologyProducesUsableSemanticLayer() {
        assertThat(semanticLayer.availableMetrics()).isNotEmpty();
        assertThat(semanticLayer.availableDimensions()).isNotEmpty();
        assertThat(semanticLayer.caliberVersion()).isNotBlank();
    }

    @Test
    @DisplayName("应用上下文 用内置语义层能生成带溯源的只读 SQL")
    void builtinSemanticLayerGeneratesTraceableSql() {
        var resolved = queryResolver.resolve(
                new io.github.itaudio.agentplatform.bi.query.ResolvedQuery.Request(
                        "total_sales_amount",
                        java.util.List.of("region"),
                        java.util.Map.of("region", "华东区"),
                        java.util.Map.of()));
        var generated = sqlGenerator.generate(resolved);

        assertThat(generated.sql()).startsWith("SELECT");
        assertThat(generated.usedMetricIds()).containsExactly("total_sales_amount");
        assertThat(generated.usedTables()).isNotEmpty();
        assertThat(generated.caliberVersion()).isNotBlank();
        new io.github.itaudio.agentplatform.bi.query.ReadOnlyGuard()
                .assertReadOnly(generated.sql());
    }
}
