package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Chroma 报文里的单条命中 —— 客户端内部的传输模型。
 *
 * <p><b>为什么单独建一个传输模型而不直接产出 {@code RetrievalHit}</b>：
 * Chroma 的查询响应是<b>按列</b>组织的（{@code ids} / {@code documents} /
 * {@code distances} / {@code metadatas} 四个平行数组），
 * 而 {@code RetrievalHit} 是<b>按行</b>组织的。
 * 转换发生在客户端内部，端口层拿到的永远是按行组织的命中 ——
 * Chroma 的报文形态不会漏到端口契约上。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param sourceId 来源标识
 * @param score    相关度分数（越大越相似）
 * @param snippet  命中片段
 */
public record ChromaHit(String sourceId, double score, String snippet) {

    /**
     * 构造一条命中。
     *
     * @param sourceId 来源标识；不可为空白
     * @param score    相关度分数
     * @param snippet  命中片段
     * @throws IllegalArgumentException 来源标识为空白时抛出
     */
    public ChromaHit {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("来源标识不能为空 —— 命中必须可溯源");
        }
    }

    /**
     * 把 Chroma 的<b>距离</b>换算成检索命中的<b>分数</b>。
     *
     * <p><b>为什么要换算而不是直接透传</b>：
     * Chroma 默认的距离度量是 L2 距离，取值 {@code [0, +∞)}，
     * <b>越小越相似</b>；而检索命中的分数约定是<b>越大越相似</b>。
     * 直接透传会让排序整个反过来 ——
     * 最不相关的片段排在最前，
     * 而契约要求「最相关的排在最前」。
     *
     * <p><b>为什么用 {@code 1 / (1 + distance)} 而不是 {@code 1 - distance}</b>：
     * L2 距离没有上界，{@code 1 - distance} 在距离大于 1 时会变成负数 ——
     * 那会让「分数」失去「越大越相似」的单调性保证。
     * {@code 1 / (1 + d)} 在 {@code d ≥ 0} 上恒为 {@code (0, 1]} 且严格单调递减，
     * 既保持顺序又不越界。
     *
     * @param distance Chroma 返回的距离
     * @return 检索分数
     */
    public static double scoreOf(double distance) {
        if (distance < 0.0d) {
            // 距离不应为负 —— 若出现说明服务端度量口径变了。
            // 夹到 0 保证分数仍在 (0, 1] 内，且不抛异常打断检索。
            return 1.0d;
        }
        return 1.0d / (1.0d + distance);
    }

    /**
     * 把列式报文还原成行式命中列表。
     *
     * <p><b>为什么按最短列截断</b>：
     * Chroma 的四个平行数组理论等长，但服务端裁剪或异常时可能出现长度不一致。
     * 此时以最短列为准 —— 多出来的行缺少必要字段，
     * 造出来���命中会带着空来源标识流进答案，那比少几条更糟。
     *
     * @param ids       来源标识列
     * @param documents 文档列
     * @param distances 距离列
     * @return 命中列表
     */
    public static java.util.List<ChromaHit> assemble(
            java.util.List<String> ids,
            java.util.List<String> documents,
            java.util.List<Double> distances) {
        int size = Math.min(ids.size(), Math.min(documents.size(), distances.size()));
        java.util.List<ChromaHit> hits = new java.util.ArrayList<>(size);
        for (int index = 0; index < size; index++) {
            String sourceId = ids.get(index);
            if (sourceId == null || sourceId.isBlank()) {
                // 无来源标识的命中不可溯源 —— 直接丢弃，不让它流进答案。
                continue;
            }
            hits.add(new ChromaHit(
                    sourceId,
                    scoreOf(distances.get(index)),
                    documents.get(index) == null ? "" : documents.get(index)));
        }
        return java.util.List.copyOf(hits);
    }

    /**
     * 构造一个空的元数据映射 —— 供调用方在不需要元数据时复用。
     *
     * @return 空映射
     */
    public static Map<String, String> emptyMetadata() {
        return new LinkedHashMap<>();
    }
}
