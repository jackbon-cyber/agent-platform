package io.github.itaudio.agentplatform.adapter.memory.pgvector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.LexicalBagEmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * pgvector 存储的 SQL 结构守护 —— <b>不需要数据库</b>，始终执行。
 *
 * <p><b>为什么需要它</b>：集成测试在本机因 Docker 不可用而跳过，
 * 若 SQL 的作用域过滤是错的，就<b>没有任何测试会失败</b> ——
 * 那正是「集成测试跳过等于没有测试」的陷阱。
 * 本测试用动态代理捕获实际发出的 SQL，断言：
 * <ul>
 *   <li>每一条读写语句都带 {@code tenant_id = ? AND owner_key = ?}；</li>
 *   <li>作用域来自注入的 {@link ScopeResolver}，而非方法参数；</li>
 *   <li>检索使用 pgvector 的余弦距离算子。</li>
 * </ul>
 *
 * <p>这让 5.2 的核心安全性质（强制作用域过滤）<b>在本机始终被校验</b>。
 */
class PgVectorLongTermStoreSqlTest {

    /**
     * 向量维度 —— 必须与迁移脚本的 {@code vector(1536)} 一致。
     *
     * <p><b>为什么不用一个小维度</b>：维度已成为装配期的硬约束
     * （与迁移脚本声明不一致即拒绝构造），
     * 测试用「随手写的小数字」会立刻被这条约束拦下。
     */
    private static final int DIMENSIONS = PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS;

    /** 捕获到的 SQL 与绑定值。 */
    private static final class Captured {
        private final List<String> statements = new ArrayList<>();
        private final List<String> boundValues = new ArrayList<>();
        private final List<float[]> boundArrays = new ArrayList<>();
        /**
         * 绑定参数用过的序号 —— 用于断言「绑定数与 SQL 里的占位符数一致」。
         *
         * <p><b>为什么单独记</b>：绑定数与占位符数不一致时，数据库报的是
         * {@code Invalid value N for parameterIndex}，
         * 完全不指向「某个方言的谓词少写了一个 {@code ?}」这个真实成因。
         * 有了这份记录，契约就能在<b>不连数据库</b>的情况下被断言。
         */
        private final List<Integer> boundParameterIndexes = new ArrayList<>();
    }

    /** 可切换当前作用域的解析器。 */
    private static final class MutableScopeResolver implements ScopeResolver {
        private MemoryScope scope;

        private MutableScopeResolver(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }

        @Override
        public MemoryScope currentScope() {
            return scope;
        }

        private void switchTo(String tenantId, String ownerKey) {
            this.scope = new MemoryScope(tenantId, ownerKey);
        }
    }

    @Test
    @DisplayName("5.2 检索 SQL 强制带作用域过滤条件")
    void searchSqlAlwaysCarriesScopeFilter() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        assertThat(captured.statements).hasSize(1);
        assertThat(captured.statements.get(0))
                .as("R-T5-1：作用域过滤必须写进 SQL")
                .contains("tenant_id = ?")
                .contains("owner_key = ?");
        assertThat(captured.boundValues)
                .as("作用域的值来自 ScopeResolver")
                .contains("tenant-1", "alice");
    }

    @Test
    @DisplayName("5.2 按标识读取 SQL 强制带作用域过滤条件")
    void findSqlAlwaysCarriesScopeFilter() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.find("record-1");

        assertThat(captured.statements.get(0))
                .contains("tenant_id = ?")
                .contains("owner_key = ?");
    }

    @Test
    @DisplayName("5.2 遗忘 SQL 强制带作用域过滤条件")
    void forgetSqlAlwaysCarriesScopeFilter() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.forget("record-1");

        assertThat(captured.statements.get(0))
                .contains("tenant_id = ?")
                .contains("owner_key = ?");
    }

    @Test
    @DisplayName("5.2 归并的读取与软删除 SQL 都带作用域过滤条件")
    void consolidateSqlAlwaysCarriesScopeFilter() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.consolidate(List.of("record-1"));

        assertThat(captured.statements)
                .as("归并的读取与软删除都不例外")
                .isNotEmpty()
                .allSatisfy(sql -> assertThat(sql).contains("tenant_id = ?").contains("owner_key = ?"));
    }

    @Test
    @DisplayName("5.2 作用域切换后，SQL 绑定的是新的作用域值")
    void scopeSwitchChangesTheBoundValues() {
        Captured captured = new Captured();
        MutableScopeResolver resolver = new MutableScopeResolver("tenant-1", "alice");
        PgVectorLongTermStore store = newStore(captured, resolver);

        resolver.switchTo("tenant-2", "bob");
        store.search("记忆", 5);

        assertThat(captured.boundValues)
                .contains("tenant-2", "bob")
                .doesNotContain("tenant-1", "alice");
    }

    @Test
    @DisplayName("5.2 检索 SQL 使用 pgvector 余弦距离算子")
    void searchSqlUsesPgVectorOperator() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        assertThat(captured.statements.get(0))
                .as("向量检索必须用 pgvector 的 <=> 算子 —— 否则配的索引不会被用上")
                .contains("<=>")
                .contains("embedding");
    }

    @Test
    @DisplayName("5.2 检索 SQL 的布尔谓词必须是真正的布尔表达式")
    void searchSqlUsesABooleanPredicateNotADistanceValue() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        String sql = captured.statements.get(0);
        // 【修复记录】此前谓词是 `AND embedding <=> ?` —— 距离算子返回 double precision，
        // 而 PostgreSQL 的 WHERE 只接受 boolean，数据库报
        // `argument of WHERE must be type boolean, not type double precision`。
        // 该缺陷因集成测试从未真正执行而长期未被发现。
        assertThat(sql)
                .as("WHERE 里的谓词必须是布尔表达式，不能用距离算子冒充")
                .contains("embedding IS NOT NULL")
                .doesNotContain("AND embedding <=>");
    }

    @Test
    @DisplayName("5.2 检索 SQL 的向量绑定参数必须显式转成 vector")
    void searchSqlCastsTheVectorBindingToVectorType() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        // 【修复记录】JDBC 把向量绑定成 real[]，而 pgvector 的 <=> 算子只接受 vector，
        // 二者之间没有隐式转换，数据库报 `operator does not exist: vector <=> real[]`。
        assertThat(captured.statements.get(0))
                .as("距离算子里的绑定参数必须显式转成 vector")
                .contains("?::vector");
    }

    @Test
    @DisplayName("5.2 抽接缝不得改变生产 SQL 的作用域过滤与语义结构")
    void productionSqlIsUnchangedByTheDialectSeam() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        assertThat(captured.statements.get(0))
                .as("生产检索语句的语义结构必须保持 —— 抽接缝是为了可测性，不是为了改语义")
                .isEqualTo("SELECT id, tenant_id, owner_key, content, weight, created_at"
                        + " FROM " + PgVectorLongTermStore.TABLE_NAME
                        + " WHERE tenant_id = ? AND owner_key = ? AND forgotten = FALSE"
                        + " AND embedding IS NOT NULL"
                        + " ORDER BY embedding <=> ?::vector"
                        + " LIMIT ?");
    }

    @Test
    @DisplayName("5.2 归档查询 SQL 强制带作用域过滤条件")
    void archivedSqlAlwaysCarriesScopeFilter() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.archived(10);

        assertThat(captured.statements).hasSize(1);
        assertThat(captured.statements.get(0))
                .as("归档查询同样不得成为跨主体读取的旁路")
                .contains("tenant_id = ?")
                .contains("owner_key = ?")
                .contains("forgotten = TRUE");
        assertThat(captured.boundValues).contains("tenant-1", "alice");
    }

    @Test
    @DisplayName("5.2 嵌入策略由构造注入 —— 向量化不是存储的硬编码职责")
    void embeddingStrategyIsInjectedAndUsed() {
        Captured captured = new Captured();
        // 一个与任何词形计数袋都不同的策略：把向量的每一槽都固定为 7.0。
        EmbeddingStrategy strategy = new EmbeddingStrategy() {
            @Override
            public float[] embed(String text) {
                float[] vector = new float[DIMENSIONS];
                java.util.Arrays.fill(vector, 7.0f);
                return vector;
            }

            @Override
            public int dimensions() {
                return DIMENSIONS;
            }
        };
        PgVectorLongTermStore store = new PgVectorLongTermStore(
                new MutableScopeResolver("tenant-1", "alice"),
                () -> connection(captured),
                DIMENSIONS,
                java.time.Clock.systemUTC(),
                strategy);

        store.remember("一条记忆");

        assertThat(store.embeddingStrategy()).isSameAs(strategy);
        assertThat(captured.boundArrays)
                .as("注入策略产出的向量必须真的被写入")
                .isNotEmpty();
        assertThat(captured.boundArrays.get(0))
                .as("写入的向量必须来自注入策略，而非存储内置的编码")
                .containsOnly(7.0f);
    }

    @Test
    @DisplayName("5.2 嵌入策略维度与存储维度不一致时立即拒绝")
    void embeddingStrategyDimensionMismatchIsRejected() {
        EmbeddingStrategy strategy = new EmbeddingStrategy() {
            @Override
            public float[] embed(String text) {
                return new float[4];
            }

            @Override
            public int dimensions() {
                return 4;
            }
        };

        assertThatThrownBy(() -> new PgVectorLongTermStore(
                new MutableScopeResolver("tenant-1", "alice"),
                () -> connection(new Captured()),
                DIMENSIONS,
                java.time.Clock.systemUTC(),
                strategy))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维度");
    }

    @Test
    @DisplayName("5.2 默认嵌入策略显式命名为词形计数袋 —— 非语义嵌入")
    void defaultEmbeddingStrategyIsLexicalBag() {
        PgVectorLongTermStore store = newStore(new Captured(), new MutableScopeResolver("tenant-1", "alice"));

        assertThat(store.embeddingStrategy())
                .isInstanceOf(LexicalBagEmbeddingStrategy.class);
    }

    @Test
    @DisplayName("5.2 参数非法时立即拒绝")
    void rejectsInvalidArguments() {
        PgVectorLongTermStore store = newStore(new Captured(), new MutableScopeResolver("tenant-1", "alice"));

        assertThatThrownBy(() -> store.search("", 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.search("记忆", 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.remember(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.find(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.consolidate(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.2 向量维度与迁移脚本声明不一致时装配期立即拒绝")
    void dimensionMismatchWithMigrationScriptIsRejectedAtConstructionTime() {
        // 迁移脚本把 embedding 列声明为 vector(1536) —— 维度不是数据库能自动兼容的，
        // 写别的维度进去会直接失败。若等到第一次写库才暴露，错误信息是数据库侧的措辞，
        // 使用者要自己反推「是维度配错了」；装配期就报错能早得多。
        assertThatThrownBy(() -> new PgVectorLongTermStore(
                new MutableScopeResolver("tenant-1", "alice"),
                () -> connection(new Captured()),
                768,
                java.time.Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("维度")
                .hasMessageContaining("1536");
    }

    @Test
    @DisplayName("5.2 迁移脚本声明的维度与实现常量一致")
    void migrationScriptDimensionMatchesTheImplementationConstant() {
        assertThat(PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS)
                .as("实现常量必须与迁移脚本 V1__agent_platform_memory.sql 的 vector(1536) 一致 —— "
                        + "两者本就该是同一份事实")
                .isEqualTo(1536);
    }

    @Test
    @DisplayName("5.2 绑定参数数必须与 SQL 里的占位符数一致")
    void boundParameterCountMatchesPlaceholderCountInSql() {
        Captured captured = new Captured();
        PgVectorLongTermStore store = newStore(captured, new MutableScopeResolver("tenant-1", "alice"));

        store.search("记忆", 5);

        assertThat(captured.statements).hasSize(1);
        String sql = captured.statements.get(0);
        long placeholderCount = sql.chars().filter(character -> character == '?').count();
        assertThat(captured.boundParameterIndexes)
                .as("绑定参数数必须与 SQL 里的 `?` 数一致 —— 不一致时数据库只报 parameterIndex 越界，"
                        + "完全不指向真实成因")
                .hasSize((int) placeholderCount);
        assertThat(captured.boundParameterIndexes)
                .as("绑定序号必须从 1 连续递增 —— 跳号或重号都意味着绑定错位")
                .isEqualTo(java.util.stream.IntStream.rangeClosed(1, (int) placeholderCount)
                        .boxed()
                        .toList());
    }

    /** 创建一个捕获 SQL 的 pgvector 存储。 */
    private static PgVectorLongTermStore newStore(Captured captured, ScopeResolver resolver) {
        return new PgVectorLongTermStore(resolver, () -> connection(captured), DIMENSIONS);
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
                PgVectorLongTermStoreSqlTest.class.getClassLoader(),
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
                                // 记录装入数据库的向量分量 —— 证明注入策略的产出真的被使用。
                                Object[] boxed = (Object[]) args[1];
                                float[] components = new float[boxed.length];
                                for (int index = 0; index < boxed.length; index++) {
                                    components[index] = ((Number) boxed[index]).floatValue();
                                }
                                captured.boundArrays.add(components);
                                return java.lang.reflect.Proxy.newProxyInstance(
                                        PgVectorLongTermStoreSqlTest.class.getClassLoader(),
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
                PgVectorLongTermStoreSqlTest.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "setString" -> {
                            captured.boundValues.add(String.valueOf(args[1]));
                            captured.boundParameterIndexes.add((Integer) args[0]);
                            return null;
                        }
                        case "setArray" -> {
                            captured.boundParameterIndexes.add((Integer) args[0]);
                            return null;
                        }
                        case "setInt" -> {
                            captured.boundParameterIndexes.add((Integer) args[0]);
                            return null;
                        }
                        case "executeUpdate" -> {
                            return 1;
                        }
                        case "executeQuery" -> {
                            return resultSet();
                        }
                        case "executeBatch" -> {
                            return new int[0];
                        }
                        case "close" -> {
                            return null;
                        }
                        default -> {
                            return defaultValue(method);
                        }
                    }
                });
    }

    /** 创建一个空结果集。 */
    private static ResultSet resultSet() {
        return (ResultSet) Proxy.newProxyInstance(
                PgVectorLongTermStoreSqlTest.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> {
                    if ("next".equals(method.getName())) {
                        return false;
                    }
                    if ("close".equals(method.getName())) {
                        return null;
                    }
                    return defaultValue(method);
                });
    }

    /**
     * 返回方法的默认返回值。
     *
     * @param method 被调用的方法
     * @return 适合该返回类型的默认值
     */
    private static Object defaultValue(Method method) {
        Class<?> returnType = method.getReturnType();
        if (!returnType.isPrimitive()) {
            return null;
        }
        if (returnType == boolean.class) {
            return false;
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
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == char.class) {
            return (char) 0;
        }
        return null;
    }
}
