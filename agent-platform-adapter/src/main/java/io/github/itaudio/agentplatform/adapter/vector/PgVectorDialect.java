package io.github.itaudio.agentplatform.adapter.vector;

/**
 * pgvector 方言 —— 生产的唯一实现。
 *
 * <p>产出的 SQL 与向量检索改造前<b>逐字一致</b>：
 * {@code vector(1536)} 列、{@code <=>} 余弦距离算子、{@code float4} 数组元素类型。
 * 这是「为可测性抽接缝」必须守住的底线 ——
 * 抽接缝不是改生产行为，若生产 SQL 变了，测试通过也无意义。
 *
 * <p><b>为什么表名与列类型不在这里</b>：
 * 表名与维度声明是<b>每张表各自的</b>事实 ——
 * 长期记忆表与知识文档表的表名不同，维度声明也不同。
 * 把它们塞进方言会让「方言」同时承担「算子约定」与「表结构」两件事，
 * 而前者是共享的、后者是各自的 ——
 * 混在一起后，每加一张表就要新增一个方言实现，那是错误的抽象方向。
 * 因此方言只表达<b>算子与绑定约定</b>，
 * 表名与列类型由使用方（各存储实现）自己给出。
 */
public final class PgVectorDialect implements VectorSqlDialect {

    /** 生产方言的单例 —— 无状态，可安全共享。 */
    public static final PgVectorDialect INSTANCE = new PgVectorDialect();

    private PgVectorDialect() {
    }

    @Override
    public String cosineDistance(String columnExpression, String boundExpression) {
        // pgvector 的余弦距离算子 —— 与 HNSW(vector_cosine_ops) 索引对应。
        return columnExpression + " <=> " + boundExpression;
    }

    @Override
    public String vectorPresencePredicate(String columnExpression, String boundExpression) {
        // 「向量存在」用 IS NOT NULL 表达 —— 这是真正的布尔谓词。
        //
        // 【修复记录】此前这里返回的是距离表达式本身（`embedding <=> ?`），
        // 理由是「PostgreSQL 里非零数值即为真」。
        // 该推理只覆盖了「值为真」这一半，却忽略了「类型」这一半：
        // PostgreSQL 的 WHERE 只接受 boolean，`<=>` 返回的是 double precision，
        // 于是数据库报 `argument of WHERE must be type boolean, not type double precision`。
        // 该缺陷一直存在，只是因为集成测试在本机从未真正执行过而未被发现。
        return columnExpression + " IS NOT NULL";
    }

    /**
     * 生产谓词 {@code embedding IS NOT NULL} <b>不含</b>占位符 —— 不消费绑定参数。
     *
     * @return 恒为 {@code false}
     */
    @Override
    public boolean vectorPresencePredicateConsumesParameter() {
        return false;
    }

    @Override
    public String arrayElementTypeName() {
        return "float4";
    }

    /**
     * 把绑定的 {@code real[]} 显式转成 {@code vector}。
     *
     * <p>JDBC 只能把向量绑定成 {@code float4[]}（即 PostgreSQL 的 {@code real[]}），
     * 而 pgvector 的 {@code <=>} 算子只接受 {@code vector}，二者之间没有隐式转换。
     *
     * @param boundExpression 绑定参数的表达式
     * @return {@code ?::vector} 形式的类型转换
     */
    @Override
    public String vectorDistanceParameterCast(String boundExpression) {
        return boundExpression + "::vector";
    }

    @Override
    public String vectorPresenceParameterCast(String boundExpression) {
        // 布尔谓词位置不出现绑定参数 —— 无需转换。
        return "";
    }

    @Override
    public String upsertStatement(
            String tableName,
            String insertColumns,
            String placeholders,
            String conflictColumns,
            String updateColumns) {
        // PostgreSQL 的 upsert 语法 —— 冲突时更新为新值。
        StringBuilder builder = new StringBuilder("INSERT INTO ").append(tableName)
                .append(" (").append(insertColumns).append(")")
                .append(" VALUES (").append(placeholders).append(")")
                .append(" ON CONFLICT (").append(conflictColumns).append(")")
                .append(" DO UPDATE SET ");
        boolean first = true;
        for (String column : updateColumns.split(",")) {
            String trimmed = column.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (!first) {
                builder.append(", ");
            }
            builder.append(trimmed).append(" = EXCLUDED.").append(trimmed);
            first = false;
        }
        return builder.toString();
    }
}
