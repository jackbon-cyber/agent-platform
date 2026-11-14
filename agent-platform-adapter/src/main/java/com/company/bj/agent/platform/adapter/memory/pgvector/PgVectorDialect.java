package com.company.bj.agent.platform.adapter.memory.pgvector;

/**
 * pgvector 方言 —— 生产的唯一实现。
 *
 * <p>产出的 SQL 与 {@link PgVectorLongTermStore} 改造前<b>逐字一致</b>：
 * {@code vector(1536)} 列、{@code <=>} 余弦距离算子、{@code float4} 数组元素类型。
 * 这是「为可测性抽接缝」必须守住的底线 ——
 * 抽接缝不是改生产行为，若生产 SQL 变了，测试通过也无意义。
 */
final class PgVectorDialect implements PgVectorSqlDialect {

    /** 生产方言的单例 —— 无状态，可安全共享。 */
    static final PgVectorDialect INSTANCE = new PgVectorDialect();

    private PgVectorDialect() {
    }

    @Override
    public String tableName() {
        return PgVectorLongTermStore.TABLE_NAME;
    }

    @Override
    public String vectorColumnType() {
        return "vector(" + PgVectorLongTermStore.MIGRATION_VECTOR_DIMENSIONS + ")";
    }

    @Override
    public String vectorColumnDefinition() {
        return vectorColumnType() + " NOT NULL";
    }

    @Override
    public String cosineDistance(String columnExpression, String boundExpression) {
        // pgvector 的余弦距离算子 —— 与 HNSW(vector_cosine_ops) 索引对应。
        return columnExpression + " <=> " + boundExpression;
    }

    @Override
    public String vectorPresencePredicate(String columnExpression, String boundExpression) {
        // PostgreSQL 里非零数值即为真 —— 生产 SQL 原本就用距离表达式本身充当布尔谓词。
        // 这里逐字保持原样（`embedding <=> ?`），确保抽接缝<b>不改变生产 SQL</b>。
        return columnExpression + " <=> " + boundExpression;
    }

    /**
     * 生产谓词 {@code embedding <=> ?} 含一个占位符 —— 消费一个绑定参数。
     *
     * @return 恒为 {@code true}
     */
    @Override
    public boolean vectorPresencePredicateConsumesParameter() {
        return true;
    }

    @Override
    public String arrayElementTypeName() {
        return "float4";
    }
}
