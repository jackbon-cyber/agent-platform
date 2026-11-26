package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.List;

/**
 * 语义检索扩展契约 —— 知识检索的<b>扩展接入点</b>。
 *
 * <p><b>本期范围（tasks.md 7.8）</b>：本期<b>只保留声明识别与接入契约</b>，
 * <b>不实现本体语义检索算法</b>。
 * 本契约因此只表达「扩展如何被识别、如何被调用」，
 * <b>不提供任何算法骨架</b> ——
 * 本体建模、概念消歧、推理规则全部留给后续变更。
 *
 * <p><b>零技术栈（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体检索服务 SDK 类型、向量库客户端类型、
 * 本体框架类型或 HTTP SDK 类型。
 * 换语义检索实现只需换一个实现类，契约与调用方都不变。
 *
 * <p><b>与 {@link KnowledgeProvider} 的关系</b>：
 * {@code KnowledgeProvider} 是<b>通用文档检索</b>后端；
 * 本契约是<b>语义检索</b>扩展。
 * 两者是<b>并列</b>的检索路径，不是替代关系 ——
 * 未声明本扩展的智能体，检索行为与通用文档检索<b>完全一致</b>，
 * 且不产生任何额外开销。
 *
 * <p><b>与 {@code rag.ontology} 的关系</b>：
 * 能力标识 {@code rag.ontology} 已登记在契约全表内，
 * 但<b>本体语义检索算法本期尚未实现</b> ——
 * 声明它会在装配期得到<b>可定位</b>的错误（能力未注册），
 * 既不静默忽略，也不由 spec 校验拒标识。
 * 本契约是那条能力<b>未来的</b>接入形态，本期先落地契约与接入点。
 */
public interface SemanticRetrievalExtension {

    /**
     * 返回本扩展的标识。
     *
     * <p>标识出现在智能体定义的<b>配置</b>里（{@code rag.generic.semanticExtension}），
     * 不出现在定义的<b>结构</b>里 —— 与「后端由部署配置决定」同构。
     *
     * @return 扩展标识；不可为空白
     */
    String id();

    /**
     * 判断本扩展在当前环境是否可用。
     *
     * <p>可用性判定必须在<b>装配期</b>发生 ——
     * 扩展不可用时装配期失败并指明扩展不可用，
     * SHALL NOT 静默回退到通用文档检索。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 执行语义检索。
     *
     * <p>实现必须：
     * <ul>
     *   <li>只返回属于该知识库的文档；</li>
     *   <li>返回条数<b>不超过</b> {@code topK}；</li>
     *   <li>每条文档携带来源标识与元数据。</li>
     * </ul>
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param query       查询文本；不可为空白
     * @param topK        返回条数上限；必须为正整数
     * @return 命中的文档列表，按相关度降序；无命中时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws SemanticRetrievalException 语义检索失败时抛出
     */
    List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK);

    /**
     * 语义检索的失败异常。
     *
     * <p>与 {@link KnowledgeProvider.KnowledgeProviderException} <b>同构但独立</b>：
     * 语义检索的失败需要能被调用方<b>单独</b>识别 ——
     * 若共用同一异常类型，调用方无法区分「通用检索失败」与「语义检索失败」，
     * 降级策略就无从选择。
     *
     * <p>本异常类型只携带字符串信息，零技术栈类型。
     */
    class SemanticRetrievalException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明知识库、操作与原因）
         */
        public SemanticRetrievalException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SemanticRetrievalException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
