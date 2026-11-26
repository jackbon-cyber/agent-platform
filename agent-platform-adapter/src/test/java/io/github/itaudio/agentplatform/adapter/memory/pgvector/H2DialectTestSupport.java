package io.github.itaudio.agentplatform.adapter.memory.pgvector;

/**
 * H2 测试支撑 —— 余弦距离函数。
 *
 * <p><b>为什么需要它</b>：pgvector 的 {@code <=>} 是<b>算子</b>，
 * H2 的 {@code CREATE ALIAS} 只能注册<b>函数</b>。
 * 因此 H2 方言把 {@code embedding <=> ?} 表达为
 * {@code cosine_distance(embedding, ?)}，语义与 {@code <=>} 一致
 * （1 - 余弦相似度；越小越近）。
 *
 * <p><b>【重要】只能有<b>一个</b>同名方法</b>：H2 的 {@code CREATE ALIAS}
 * 要求被注册类中<b>同名方法的参数个数互不相同</b> ——
 * 同名同参数的重载（如 {@code float[]} 与 {@code Float[]} 两个版本）
 * 会让 {@code CREATE ALIAS} 直接报错
 * （"Matching Java methods must have different parameter counts"）。
 * 本类因此只保留 {@code Float[]} 版本，数组元素由 H2 的 {@code REAL ARRAY} 装箱而来。
 *
 * <p><b>它不替代什么</b>：本函数只服务于<b>持久化语义</b>的测试 ——
 * pgvector 的真实 {@code <=>} 实现与 HNSW 索引由 SQL 结构守护与
 * 有 pgvector 环境的集成测试覆盖。
 */
public final class H2DialectTestSupport {

    private H2DialectTestSupport() {
    }

    /**
     * 计算两个向量的余弦距离 —— 语义与 pgvector 的 {@code <=>} 一致。
     *
     * @param left  左向量；不可为 {@code null}
     * @param right 右向量；不可为 {@code null}
     * @return 余弦距离，取值区间 {@code [0, 2]}；零向量返回 {@link Double#MAX_VALUE}
     */
    public static double cosineDistance(Float[] left, Float[] right) {
        if (left == null || right == null) {
            throw new IllegalArgumentException("向量不能为空");
        }
        if (left.length != right.length) {
            throw new IllegalArgumentException(
                    "向量维度不一致：左为 " + left.length + "，右为 " + right.length);
        }
        double dot = 0.0d;
        double leftNorm = 0.0d;
        double rightNorm = 0.0d;
        for (int index = 0; index < left.length; index++) {
            double leftComponent = left[index] == null ? 0.0d : left[index];
            double rightComponent = right[index] == null ? 0.0d : right[index];
            dot += leftComponent * rightComponent;
            leftNorm += leftComponent * leftComponent;
            rightNorm += rightComponent * rightComponent;
        }
        if (leftNorm == 0.0d || rightNorm == 0.0d) {
            // 零向量没有方向 —— 距离视为无穷大，排在最后。
            return Double.MAX_VALUE;
        }
        double similarity = dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
        // 数值误差可能让 similarity 略微超出 [-1, 1] —— 夹紧。
        double clamped = Math.max(-1.0d, Math.min(1.0d, similarity));
        return 1.0d - clamped;
    }
}
