package io.github.itaudio.agentplatform.spi.memory;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 词形计数袋嵌入策略 —— <b>默认实现，不是语义嵌入</b>。
 *
 * <p><b>它是什么</b>：把文本切成词元，统计每个词元的出现次数，
 * 再按词元哈希散列到固定维度的向量槽位上。
 * 因此同一词的重复出现会增大该槽位的分量，不同文本只要词元重合就相近。
 *
 * <p><b>它不是什么（重要）</b>：
 * <ul>
 *   <li><b>不是语义嵌入</b>：词形不同但语义相同的内容（如「会议延期」与「会议改期」）
 *       完全不相似；词形相同但语义不同的内容（如「苹果发布新机」与「苹果公司财报」）
 *       反而相近。</li>
 *   <li><b>不是哈希投影</b>：槽位里存的是<b>词频</b>而非散列比特，
 *       因此文本长度与词频会影响向量模长。</li>
 * </ul>
 *
 * <p><b>用途</b>：仅用于验证 pgvector 的 SQL 路径与索引路径真实可用
 * —— 余弦距离算子 {@code <=>}、HNSW 索引、维度约束都能被真实执行与验证。
 * <b>向量检索的语义质量不达标</b>，接入真实嵌入模型需要外部模型服务，
 * 属后续事项（详见任务报告的未完成验收项）。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 */
public final class LexicalBagEmbeddingStrategy implements EmbeddingStrategy {

    /** 向量维度。 */
    private final int dimensions;

    /**
     * 创建词形计数袋嵌入策略。
     *
     * @param dimensions 向量维度；必须为正整数
     * @throws IllegalArgumentException 维度非正数时抛出
     */
    public LexicalBagEmbeddingStrategy(int dimensions) {
        if (dimensions <= 0) {
            throw new IllegalArgumentException("向量维度必须为正整数，实际为: " + dimensions);
        }
        this.dimensions = dimensions;
    }

    @Override
    public float[] embed(String text) {
        if (text == null) {
            throw new IllegalArgumentException("待编码的文本不能为空");
        }
        float[] vector = new float[dimensions];
        for (Map.Entry<String, Integer> entry : tokenize(text).entrySet()) {
            int slot = Math.floorMod(entry.getKey().hashCode(), dimensions);
            vector[slot] += entry.getValue();
        }
        return vector;
    }

    @Override
    public int dimensions() {
        return dimensions;
    }

    /**
     * 把文本切成词元并统计词频。
     *
     * <p>词元化：按非字母数字切分并统一小写；
     * 中文按字符切分（不依赖分词器），英文按空白与标点切分。
     *
     * @param text 文本
     * @return 词元 → 词频
     */
    private static Map<String, Integer> tokenize(String text) {
        Map<String, Integer> tokens = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }
        // 归一化：全角/半角与组合字符差异不应影响词形匹配。
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder current = new StringBuilder();
        for (int index = 0; index < normalized.length(); index++) {
            char character = normalized.charAt(index);
            if (Character.isLetterOrDigit(character)) {
                current.append(character);
            } else if (current.length() > 0) {
                tokens.merge(current.toString(), 1, Integer::sum);
                current.setLength(0);
            }
        }
        if (current.length() > 0) {
            tokens.merge(current.toString(), 1, Integer::sum);
        }
        return tokens;
    }
}
