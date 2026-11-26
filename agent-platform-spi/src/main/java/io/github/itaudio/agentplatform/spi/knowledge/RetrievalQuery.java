package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.List;
import java.util.Map;

/**
 * 检索查询 —— 一次检索请求的完整描述。
 *
 * <p><b>为什么用值对象承载查询条件</b>：
 * 检索端口要支持多种检索模式（向量 / 关键词 / 混合 / 结构化过滤），
 * 每种模式的参数组合不同。若把参数摊平进方法签名，
 * 就会出现「参数越多、方法越多」的组合爆炸 ——
 * 每加一种检索模式就要加一个方法，调用方被迫记住一堆近似的方法。
 * 收进一个查询对象后，端口<b>只有一个</b>检索方法，
 * 模式差异表达为查询对象的字段差异。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现向量库客户端类型、数据库类型或任何框架类型。
 *
 * @param knowledgeId 知识库标识；不可为空白
 * @param text        查询文本；不可为空白
 * @param topK        返回条数上限；必须为正整数
 * @param mode        检索模式；不可为 {@code null}
 * @param filters     结构化过滤条件；缺省时视为空映射
 */
public record RetrievalQuery(
        String knowledgeId,
        String text,
        int topK,
        RetrievalMode mode,
        Map<String, String> filters) {

    /**
     * 规范化构造：校验必填字段并冻结过滤条件。
     *
     * <p><b>为什么在构造期就拒绝非法查询</b>：
     * 查询对象一旦非法，报错点越早越好 ——
     * 让它在构造时炸，比让它流到检索实现里再炸更容易定位。
     *
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RetrievalQuery {
        if (knowledgeId == null || knowledgeId.isBlank()) {
            throw new IllegalArgumentException("知识库标识不能为空");
        }
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("查询文本不能为空");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数，实际取值: " + topK);
        }
        mode = mode == null ? RetrievalMode.HYBRID : mode;
        filters = filters == null ? Map.of() : Map.copyOf(filters);
    }

    /**
     * 构造一条不带结构化过滤的查询。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param text        查询文本；不可为空白
     * @param topK        返回条数上限；必须为正整数
     * @param mode        检索模式
     * @return 检索查询
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static RetrievalQuery of(
            String knowledgeId, String text, int topK, RetrievalMode mode) {
        return new RetrievalQuery(knowledgeId, text, topK, mode, Map.of());
    }
}
