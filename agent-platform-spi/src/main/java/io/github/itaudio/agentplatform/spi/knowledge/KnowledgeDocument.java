package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.Map;

/**
 * 一篇入库的知识文档。
 *
 * <p><b>来源标识是契约的一部分</b>：{@link #sourceId()} 必须在检索结果中可见，
 * 使「这条知识来自哪里」成为可回溯的事实，
 * 而不是某个具体检索后端拼装出来的字符串。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 元数据以 {@link Map} 承载（键值均为字符串到字符串的映射），
 * 不出现任何检索服务 SDK 的文档类型。
 *
 * @param sourceId 来源标识；不可为空白；同一知识库内唯一
 * @param content  文档内容；不可为 {@code null}
 * @param metadata 文档元数据；不可为 {@code null}，无元数据时传空映射
 */
public record KnowledgeDocument(
        String sourceId,
        String content,
        Map<String, Object> metadata) {

    /**
     * 规范化构造：校验必填字段并冻结元数据。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public KnowledgeDocument {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("来源标识不能为空");
        }
        if (content == null) {
            throw new IllegalArgumentException("文档内容不能为空");
        }
        if (metadata == null) {
            throw new IllegalArgumentException("文档元数据不能为空（无元数据时传空映射）");
        }
        sourceId = sourceId.trim();
        metadata = Map.copyOf(metadata);
    }

    /**
     * 返回该文档归属的知识库标识。
     *
     * <p><b>为什么元数据里必有知识库标识</b>：spec 要求「返回的文档均属于该知识库」。
     * 归属信息随文档一同流转，调用方与实现都不必再猜文档来自哪个知识库。
     *
     * @return 知识库标识；缺失时返回空串
     */
    public String knowledgeId() {
        Object value = metadata.get(KNOWLEDGE_ID_METADATA_KEY);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * 元数据中承载知识库标识的键名。
     *
     * <p>本常量是<b>契约</b>：入库方与检索方据此读写同一个键，
     * 不必各自约定。
     */
    public static final String KNOWLEDGE_ID_METADATA_KEY = "knowledgeId";
}
