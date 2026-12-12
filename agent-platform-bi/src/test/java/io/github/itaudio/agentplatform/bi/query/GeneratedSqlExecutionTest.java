package io.github.itaudio.agentplatform.bi.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.itaudio.agentplatform.bi.semantic.DimensionDefinition;
import io.github.itaudio.agentplatform.bi.semantic.EntityMapping;
import io.github.itaudio.agentplatform.bi.semantic.ManualSemanticLayer;
import io.github.itaudio.agentplatform.bi.semantic.MetricDefinition;
import io.github.itaudio.agentplatform.bi.semantic.SemanticLayer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 生成 SQL 的真实执行验证 —— 在 PostgreSQL 上跑一遍。
 *
 * <p><b>为什么必须有这个测试</b>：
 * 生成器的产物是 <b>SQL 文本</b>，而「一段文本是不是合法的 SQL」，
 * 只有数据库能回答。字符串断言只能证明「包含某段文本」，
 * 证明不了「这段文本的组合是可执行的」。
 *
 * <p>本测试的存在理由是它<b>真的抓到过两类缺陷</b>：
 * <ol>
 *   <li>口径表达式里的 {@code WHERE} 落在了 SELECT 列表中 → 语法错误</li>
 *   <li>有维度列时缺 {@code GROUP BY} → 聚合与非聚合列混用报错</li>
 * </ol>
 * 这两类缺陷在任何字符串断言下都是「绿的」。
 *
 * <p><b>为什么用 Testcontainers 而不是 H2</b>：
 * H2 的 PostgreSQL 兼容模式并不完整 ——
 * 它对 {@code GROUP BY} 与聚合的严格程度与真实 PostgreSQL 不同，
 * 在 H2 上通过的 SQL 未必在 PostgreSQL 上能跑。
 * 而本测试的全部意义就是「在真实数据库上验证」，因此不能用近似品。
 */
class GeneratedSqlExecutionTest {

    /** PostgreSQL 容器 —— 复用本地已有的 pgvector 镜像。 */
    @SuppressWarnings("resource")
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("pgvector/pgvector:pg16")
                    .withDatabaseName("bi_sql_verify")
                    .withUsername("postgres")
                    .withPassword("postgres_pwd");

    /** 语义层。 */
    private static SemanticLayer semanticLayer;

    /** 解析器。 */
    private static SemanticQueryResolver resolver;

    /** 生成器。 */
    private static SqlGenerator generator;

    /** 数据库是否可用 —— 不可用时逐条测试各自跳过，与其他集成测试保持一致。 */
    private static boolean databaseAvailable;

    /** 启动失败的原因 —— 写进跳过原因里，让「为什么没跑」可读。 */
    private static RuntimeException startupFailure;

    /**
     * 启动容器并准备表与数据。
     *
     * @throws Exception 数据库连接或建表失败时抛出
     */
    @BeforeAll
    static void setUp() throws Exception {
        try {
            assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                    "Docker 环境不可用 —— 跳过真实 PostgreSQL 验证");
            POSTGRES.start();
            databaseAvailable = true;
        } catch (RuntimeException exception) {
            databaseAvailable = false;
            startupFailure = exception;
            return;
        }
        semanticLayer = new ManualSemanticLayer(
                List.of(new MetricDefinition(
                        "total_sales_amount", "销售额",
                        "SUM(order.amount_paid - order.refund_amount) WHERE order.status = 'PAID'",
                        "元", "1.0.0", "销售", List.of("region", "quarter"),
                        "sales_order",
                        List.of("amount_paid", "refund_amount", "status"), false)),
                List.of(
                        new DimensionDefinition("region", "大区", "销售", "sales_order", "region",
                                List.of("华东区", "华北区"), null, null, false),
                        new DimensionDefinition("quarter", "季度", "销售", "sales_order", "quarter",
                                List.of("2026Q1"), null, null, false)),
                List.of(new EntityMapping("sales_order", "销售订单", "销售", "sales_order",
                        List.of("amount_paid", "refund_amount", "status", "region", "quarter"), false)),
                "1.0.0");
        resolver = new SemanticQueryResolver(semanticLayer);
        generator = new SqlGenerator(semanticLayer);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE sales_order (
                        id BIGSERIAL PRIMARY KEY,
                        amount_paid BIGINT NOT NULL,
                        refund_amount BIGINT NOT NULL DEFAULT 0,
                        status VARCHAR(32) NOT NULL,
                        region VARCHAR(32) NOT NULL,
                        quarter VARCHAR(16) NOT NULL
                    )""");
            statement.execute("""
                    INSERT INTO sales_order
                        (amount_paid, refund_amount, status, region, quarter) VALUES
                        (12000000, 0, 'PAID', '华东区', '2026Q1'),
                        ( 8500000, 500000, 'PAID', '华东区', '2026Q1'),
                        ( 5200000, 0, 'PAID', '华东区', '2026Q1'),
                        ( 9600000, 300000, 'PAID', '华东区', '2026Q1'),
                        ( 4300000, 0, 'PAID', '华东区', '2026Q1'),
                        ( 7800000, 0, 'PAID', '华北区', '2026Q1'),
                        ( 6100000, 200000, 'PAID', '华北区', '2026Q1'),
                        ( 9900000, 0, 'PENDING', '华东区', '2026Q1')""");
        }
    }

    /**
     * 数据库不可用时逐条跳过 —— 类级假设会让整个测试类从报告里消失，
     * 读者无法区分「被跳过」与「根本没写」。
     */
    @BeforeEach
    void requireDatabase() {
        assumeTrue(databaseAvailable,
                "真实 PostgreSQL 不可用 —— 跳过本条测试"
                        + (startupFailure == null ? "" : "（启动失败: " + startupFailure.getMessage() + "）"));
    }

    @Test
    @DisplayName("真实执行 带维度的取数 SQL 可执行且返回正确聚合值")
    void generatedSqlExecutesAndReturnsCorrectAggregate() throws Exception {
        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("quarter", "region"),
                        Map.of("region", "华东区"), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(generated.sql())) {

            assertThat(resultSet.next()).isTrue();
            // 华东区已支付口径：1200 + 800 + 520 + 930 + 430 = 3880 万
            assertThat(resultSet.getLong("metric_value")).isEqualTo(38800000L);
            assertThat(resultSet.getString("region")).isEqualTo("华东区");
            assertThat(resultSet.getString("quarter")).isEqualTo("2026Q1");
        }
    }

    @Test
    @DisplayName("真实执行 口径自带的过滤条件生效 —— 未支付订单不计入销售额")
    void generatedSqlAppliesCaliberFilter() throws Exception {
        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"),
                        Map.of("region", "华东区"), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(generated.sql())) {

            assertThat(resultSet.next()).isTrue();
            // 若口径的 status = 'PAID' 未生效，会把 990 万的 PENDING 订单算进来。
            assertThat(resultSet.getLong("metric_value")).isEqualTo(38800000L);
        }
    }

    @Test
    @DisplayName("真实执行 注入载荷被当作字面量处理，不会截断语句")
    void injectedPayloadExecutesAsHarmlessLiteral() throws Exception {
        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request(
                        "total_sales_amount", List.of("region"),
                        Map.of("region", "华东区'; DROP TABLE sales_order; --"),
                        Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            // 载荷整体作为一个字面量参与匹配 —— 不匹配任何行，但**语句正常执行**。
            // 若转义失效导致语句被截断，这里会抛 SQLSyntaxErrorException。
            try (ResultSet resultSet = statement.executeQuery(generated.sql())) {
                assertThat(resultSet.next()).isFalse();
            }
        }

        // 表还在 —— 说明 DROP 从未成为一条独立的语句。
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(
                     "SELECT COUNT(*) FROM sales_order")) {
            assertThat(resultSet.next()).isTrue();
            assertThat(resultSet.getLong(1)).isEqualTo(8L);
        }
    }

    @Test
    @DisplayName("真实执行 无维度的取数 SQL 可执行并返回单行聚合值")
    void generatedSqlWithoutDimensionsExecutes() throws Exception {
        ResolvedQuery resolved = resolver.resolve(
                new ResolvedQuery.Request("total_sales_amount", List.of(), Map.of(), Map.of()));
        GeneratedSql generated = generator.generate(resolved);

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(generated.sql())) {

            assertThat(resultSet.next()).isTrue();
            // 全表已支付：3880（华东）+ 1370（华北）= 5250 万
            assertThat(resultSet.getLong("metric_value")).isEqualTo(52500000L);
            assertThat(resultSet.next()).isFalse();
        }
    }
}
