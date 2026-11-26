package io.github.itaudio.agentplatform.adapter.knowledge.pgvector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.knowledge.pgvector.PgVectorRetrieverAdapter;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeDocument;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalMode;
import io.github.itaudio.agentplatform.spi.knowledge.RetrievalQuery;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * pgvector 知识检索的 SQL 结构守护 —— <b>不需要数据库</b>，始终执行。
 *
 * <p><b>为什么需要它</b>：集成测试需要 pgvector 容器，
 * 环境不可用时会整类跳过。若 SQL 的知识库隔离或类型转换是错的，
 * 在没有容器的机器上就<b>没有任何测试会失败</b> ——
 * 那正是「集成测试跳过等于没有测试」的陷阱。
 * 本测试用动态代理捕获实际发出的 SQL 并断言其结构。
 *
 * <p><b>它守护的三条</b>：
 * <ul>
 *   <li>检索 SQL 必带 {@code knowledge_id = ?} —— 知识库隔离是硬要求；</li>
 *   <li>距离算子的绑定参数带 {@code ?::vector} 显式转换 ——
 *       否则数据库报 {@code operator does not exist: vector <=> real[]}；</li>
 *   <li>布尔谓词位置是 {@code IS NOT NULL} 而非距离值 ——
 *       否则数据库报 {@code argument of WHERE must be type boolean}。</li>
 * </ul>
 */
class PgVectorRetrieverAdapterSqlTest {

    /** 向量维度 —— 必须与迁移脚本的 vector(1536) 一致。 */
    private static final int DIMENSIONS = PgVectorRetrieverAdapter.MIGRATION_VECTOR_DIMENSIONS;

    /** 捕获到的 SQL 与绑定值。 */
    private static final class Captured {
        private final List<String> statements = new ArrayList<>();
        private final List<String> boundValues = new ArrayList<>();
    }

    @Test
    @DisplayName("3.3.3 检索 SQL 强制带知识库过滤条件")
    void searchSqlAlwaysCarriesKnowledgeBaseFilter() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.retrieve(RetrievalQuery.of("contract.knowledge", "查询词", 5, RetrievalMode.VECTOR));

        assertThat(captured.statements).hasSize(1);
        assertThat(captured.statements.get(0))
                .as("知识库隔离是硬要求 —— 过滤必须写进 SQL")
                .contains("knowledge_id = ?");
        assertThat(captured.boundValues)
                .as("知识库标识来自检索查询")
                .contains("contract.knowledge");
    }

    @Test
    @DisplayName("3.3.3 距离算子的绑定参数显式转成 vector")
    void distanceParameterIsCastToVector() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.retrieve(RetrievalQuery.of("contract.knowledge", "查询词", 5, RetrievalMode.VECTOR));

        assertThat(captured.statements.get(0))
                .as("JDBC 把向量绑定成 real[]，而 <=> 只接受 vector —— 必须显式转换")
                .contains("?::vector");
    }

    @Test
    @DisplayName("3.3.3 布尔谓词位置是 IS NOT NULL 而非距离值")
    void presencePredicateIsBooleanNotDistance() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.retrieve(RetrievalQuery.of("contract.knowledge", "查询词", 5, RetrievalMode.VECTOR));

        assertThat(captured.statements.get(0))
                .as("WHERE 的布尔位置只接受 boolean —— 距离值会被 PostgreSQL 拒绝")
                .contains("embedding IS NOT NULL");
        assertThat(captured.statements.get(0))
                .as("距离表达式不得出现在布尔谓词位置")
                .doesNotContain("AND embedding <=>");
    }

    @Test
    @DisplayName("3.3.3 索引 SQL 带知识库标识")
    void indexSqlCarriesKnowledgeBaseId() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.index("contract.knowledge", List.of(
                new KnowledgeDocument("source-1", "内容", Map.of())));

        assertThat(captured.statements.get(0))
                .contains("knowledge_id");
        assertThat(captured.boundValues)
                .contains("contract.knowledge", "source-1");
    }

    @Test
    @DisplayName("3.3.3 重复摄取走 upsert —— 不新增副本")
    void indexSqlUsesUpsert() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.index("contract.knowledge", List.of(
                new KnowledgeDocument("source-1", "内容", Map.of())));

        assertThat(captured.statements.get(0))
                .as("重复来源标识必须更新而非新增")
                .contains("ON CONFLICT");
    }

    @Test
    @DisplayName("3.3.3 删除 SQL 带知识库隔离条件")
    void deleteSqlCarriesKnowledgeBaseFilter() {
        Captured captured = new Captured();
        PgVectorRetrieverAdapter adapter = newAdapter(captured);

        adapter.delete("contract.knowledge", List.of("source-1"));

        assertThat(captured.statements.get(0))
                .as("删除也必须受知识库隔离约束 —— 否则能删掉别的知识库的文档")
                .contains("knowledge_id = ?");
    }

    @Test
    @DisplayName("3.3.3 不支持结构化过滤时明确失败而不是静默降级")
    void unsupportedFilteredModeFailsExplicitly() {
        PgVectorRetrieverAdapter adapter = newAdapter(new Captured());

        assertThatThrownBy(() -> adapter.retrieve(RetrievalQuery.of(
                "contract.knowledge", "查询词", 5, RetrievalMode.FILTERED)))
                .as("静默返回向量检索结果会让调用方以为拿到了过滤结果")
                .isInstanceOf(io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort
                        .KnowledgeRetrieverException.class)
                .hasMessageContaining("不支持结构化过滤");
    }

    @Test
    @DisplayName("3.3.3 嵌入策略维度与迁移脚本不一致时构造期拒绝")
    void mismatchedDimensionIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new PgVectorRetrieverAdapter(
                () -> connection(new Captured()),
                new LexicalBagEmbeddingStrategy(768)))
                .as("维度不一致必须在装配期失败 —— 等到第一次写库才报错离现场太远")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("768")
                .hasMessageContaining("1536");
    }

    /**
     * 创建一个捕获 SQL 与绑定值的适配器。
     *
     * @param captured 捕获器
     * @return 适配器
     */
    private static PgVectorRetrieverAdapter newAdapter(Captured captured) {
        return new PgVectorRetrieverAdapter(
                () -> connection(captured),
                new LexicalBagEmbeddingStrategy(DIMENSIONS));
    }

    /**
     * 创建一个捕获 SQL 与绑定值的假连接。
     *
     * <p>用动态代理而非手写实现 —— {@code java.sql.Connection} 有上百个方法，
     * 手写实现既冗长又易漏；代理只需处理实际被调用的方法。
     *
     * @param captured 捕获器
     * @return 假连接
     */
    private static Connection connection(Captured captured) {
        return (Connection) Proxy.newProxyInstance(
                PgVectorRetrieverAdapterSqlTest.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "prepareStatement" -> {
                                captured.statements.add(String.valueOf(args[0]));
                                return statement(captured);
                            }
                            case "createArrayOf" -> {
                                return Proxy.newProxyInstance(
                                        PgVectorRetrieverAdapterSqlTest.class.getClassLoader(),
                                        new Class<?>[] {java.sql.Array.class},
                                        (proxy2, method2, args2) -> defaultValue(method2));
                            }
                            case "close", "commit", "rollback", "setAutoCommit" -> {
                                return null;
                            }
                            default -> {
                                return defaultValue(method);
                            }
                        }
                    }
                });
    }

    /**
     * 创建一个捕获绑定值的假语句。
     *
     * @param captured 捕获器
     * @return 假语句
     */
    private static PreparedStatement statement(Captured captured) {
        return (PreparedStatement) Proxy.newProxyInstance(
                PgVectorRetrieverAdapterSqlTest.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        switch (method.getName()) {
                            case "setString", "setInt", "setLong", "setDouble" -> {
                                captured.boundValues.add(String.valueOf(args[1]));
                                return null;
                            }
                            case "executeQuery" -> {
                                return Proxy.newProxyInstance(
                                        PgVectorRetrieverAdapterSqlTest.class.getClassLoader(),
                                        new Class<?>[] {ResultSet.class},
                                        (proxy2, method2, args2) -> {
                                            if ("next".equals(method2.getName())) {
                                                return false;
                                            }
                                            return defaultValue(method2);
                                        });
                            }
                            case "executeUpdate" -> {
                                return 0;
                            }
                            case "executeBatch" -> {
                                // JDBC 的 executeBatch 返回 int[] —— 每条语句的更新行数。
                                // 返回 int 会让调用方在 .length 处抛 ClassCastException，
                                // 那是一条完全不指向「假语句返回类型不对」的诊断。
                                return new int[] {1};
                            }
                            case "addBatch" -> {
                                return null;
                            }
                            case "close", "commit", "rollback", "setAutoCommit" -> {
                                return null;
                            }
                            default -> {
                                return defaultValue(method);
                            }
                        }
                    }
                });
    }

    /**
     * 返回方法返回类型的缺省值。
     *
     * @param method 被调用的方法
     * @return 缺省值
     */
    private static Object defaultValue(Method method) {
        Class<?> returnType = method.getReturnType();
        if (returnType == boolean.class) {
            return Boolean.FALSE;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == double.class) {
            return 0.0d;
        }
        if (returnType == float.class) {
            return 0.0f;
        }
        if (returnType == void.class) {
            return null;
        }
        return null;
    }
}
