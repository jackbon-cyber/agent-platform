package io.github.itaudio.agentplatform.spi.knowledge;

/**
 * 检索命中 —— 一次检索的一条结果。
 *
 * <p><b>为什么必须带溯源标识</b>：
 * 检索结果最终会被智能体引用到给用户的答案里。
 * 没有溯源标识，答案里的每一句话都无法回溯到具体来源 ——
 * 「哪个文件、哪一段、哪个版本」无从查证，
 * 「答案对不对」就变成无法验证的事。
 * 因此溯源标识是<b>契约的必填项</b>，不是可选元数据。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param sourceId    来源标识；不可为空白 —— 用于回溯到具体文档与片段
 * @param score       相关度分数；取值语义由实现定义，须在实现文档中说明
 * @param snippet     命中片段；不可为 {@code null}
 * @param metadata    附加元数据；缺省时视为空映射
 */
public record RetrievalHit(
        String sourceId,
        double score,
        String snippet,
        java.util.Map<String, String> metadata) {

    /**
     * 规范化构造：校验必填字段并冻结元数据。
     *
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetrievalHit {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("来源标识不能为空 —— 命中必须可溯源");
        }
        snippet = snippet == null ? "" : snippet;
        metadata = metadata == null ? java.util.Map.of() : java.util.Map.copyOf(metadata);
    }

    /**
     * 构造一条不带元数据的命中。
     *
     * @param sourceId 来源标识；不可为空白
     * @param score    相关度分数
     * @param snippet  命中片段
     * @return 检索命中
     * @throws IllegalArgumentException 来源标识为空白时抛出
     */
    public static RetrievalHit of(String sourceId, double score, String snippet) {
        return new RetrievalHit(sourceId, score, snippet, java.util.Map.of());
    }
}
