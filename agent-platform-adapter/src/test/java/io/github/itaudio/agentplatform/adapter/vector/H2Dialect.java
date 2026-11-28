package io.github.itaudio.agentplatform.adapter.vector;

/**
 * H2 方言 —— 让同一套向量持久化语义能在<b>另一个真实 SQL 引擎</b>上被完整执行。
 *
 * <p><b>它是什么</b>：把 pgvector 的两个专属特性替换成 H2 能表达的等价物：
 * <ul>
 *   <li>{@code vector(1536)} 列 → H2 的 {@code REAL ARRAY}（pgvector 的向量列
 *       底层同样是 {@code float4[]}）；</li>
 *   <li>{@code <=>} 余弦距离算子 → H2 的自定义函数 {@code cosine_distance(array, array)}，
 *       由测试注册。</li>
 * </ul>
 *
 * <p><b>它不是什么</b>：<b>不是</b> pgvector 的等价实现。
 * 本方言覆盖的是<b>持久化语义</b>（作用域过滤、软删除、重启后仍可读、
 * 跨实例一致、归并不丢信息）—— 这些与向量检索实现无关。
 * pgvector 专属的 {@code <=>} 算子与 HNSW 余弦距离索引
 * 由 {@code PgVectorLongTermStoreSqlTest}（SQL 结构守护，始终执行）覆盖。
 *
 * <p><b>为什么需要它</b>：此前这 6 条语义只存在于 pgvector 集成测试里，
 * 而该测试在本机因拉不到镜像而<b>整类跳过</b> ——
 * 结果「服务重启后记忆仍可读」「跨实例读取行为一致」这两条验收句
 * <b>实际从未被验证过</b>，却因为「有测试文件」而看不出缺口。
 * 本方言让它们在没有 pgvector 的机器上依然<b>真跑</b>。
 */
public final class H2Dialect implements VectorSqlDialect {

    /** H2 方言的单例 —— 无状态，可安全共享。 */
    public static final H2Dialect INSTANCE = new H2Dialect();

    /** 余弦距离函数名 —— 测试须以同名注册该函数。 */
    public static final String COSINE_DISTANCE_FUNCTION = "cosine_distance";

    private H2Dialect() {
    }

    @Override
    public String cosineDistance(String columnExpression, String boundExpression) {
        // H2 没有 <=> 算子，用同名语义的函数替代。
        return COSINE_DISTANCE_FUNCTION + "(" + columnExpression + ", " + boundExpression + ")";
    }

    /**
     * 返回「向量非空」的谓词表达式。
     *
     * <p><b>为什么要单独一条</b>：pgvector 的 {@code <=>} 返回<b>距离值</b>，
     * 把它放在 {@code WHERE} 的布尔位置会让 PostgreSQL 报
     * {@code argument of WHERE must be type boolean, not type double precision}。
     * H2 的函数返回 {@code DOUBLE}，在 {@code WHERE} 里会被当作布尔求值
     * （非零即真）—— 语义虽相近，但 H2 对 {@code DOUBLE} 的布尔转换在
     * {@code NaN} 等边界上与 PostgreSQL 不一致。
     *
     * <p>因此这里改用显式谓词 {@code IS NOT NULL}，
     * 语义明确且两个引擎一致：向量存在即可参与检索。
     *
     * @param columnExpression 向量列的表达式
     * @param boundExpression  绑定参数的表达式
     * @return 布尔谓词表达式
     */
    @Override
    public String vectorPresencePredicate(String columnExpression, String boundExpression) {
        return columnExpression + " IS NOT NULL";
    }

    /**
     * H2 谓词 {@code embedding IS NOT NULL} <b>不含</b>占位符 —— 不消费绑定参数。
     *
     * <p><b>为什么必须显式声明</b>：绑定数必须与 SQL 里的占位符数一致。
     * 若此处仍绑定一个参数，数据库会报
     * {@code Invalid value 5 for parameterIndex} ——
     * 而这条错误完全不指向「谓词少写了一个 {@code ?}」这个真实成因。
     *
     * @return 恒为 {@code false}
     */
    @Override
    public boolean vectorPresencePredicateConsumesParameter() {
        return false;
    }

    @Override
    public String arrayElementTypeName() {
        return "REAL";
    }

    /**
     * H2 的向量列就是 {@code REAL ARRAY} —— 距离函数直接接收数组，不需要类型转换。
     *
     * @param boundExpression 绑定参数的表达式
     * @return 原样返回绑定参数表达式（不施加任何转换）
     */
    @Override
    public String vectorDistanceParameterCast(String boundExpression) {
        return boundExpression;
    }

    /**
     * H2 的布尔谓词 {@code embedding IS NOT NULL} 不出现绑定参数 —— 无需转换。
     *
     * @param boundExpression 绑定参数的表达式
     * @return 空串（不施加任何转换）
     */
    @Override
    public String vectorPresenceParameterCast(String boundExpression) {
        return "";
    }

    @Override
    public String upsertStatement(
            String tableName,
            String insertColumns,
            String placeholders,
            String conflictColumns,
            String updateColumns) {
        // H2 没有 {@code ON CONFLICT} —— 它用 {@code MERGE INTO ... KEY (...)} 表达同一语义。
        //
        // <p><b>为什么 H2 也能跑这套 upsert 语义</b>：
        // 「重复写入即更新」是<b>数据正确性</b>要求，不是 pgvector 专属特性 ——
        // 因此它应当能在另一个真实 SQL 引擎上被验证，
        // 而不是只能等 pgvector 环境可用时才第一次被执行。
        //
        // <p><b>为什么用 {@code MERGE} 而不是 {@code ON CONFLICT}</b>：
        // H2 的 {@code MERGE INTO ... KEY (cols)} 在键已存在时执行更新、
        // 不存在时插入 ——
        // 与 {@code ON CONFLICT ... DO UPDATE} 的语义完全一致，
        // 而 {@code ON CONFLICT} 在 H2 上是语法错误。
        //
        // <p><b>H2 的 MERGE 语法</b>：
        // {@code MERGE INTO 表名 (列...) KEY (列...) VALUES (...)}
        // —— 键命中时<b>更新为新值</b>、未命中时插入，
        // 与 {@code ON CONFLICT ... DO UPDATE} 的语义完全一致。
        //
        // <p><b>为什么必须列出列名</b>：
        // 不带列清单时 H2 要求 {@code VALUES} 的值个数与<b>表的全列数</b>一致，
        // 而表里还有 {@code created_at} 这一列由默认值填充 ——
        // 于是报「Column count does not match」。
        // 显式列出待写列既避开这个限制，也让「哪些列参与 upsert」成为可读的事实。
        return "MERGE INTO " + tableName
                + " (" + insertColumns + ")"
                + " KEY (" + conflictColumns + ")"
                + " VALUES (" + placeholders + ")";
    }
}
