package io.github.itaudio.agentplatform.spi.knowledge;

import java.util.List;

/**
 * 知识检索后端契约 —— 可替换的技术栈接口。
 *
 * <p><b>技术栈可替换（R-T5-2）</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何具体检索服务 SDK 类型（向量库客户端、检索服务客户端、
 * HTTP SDK、数据库驱动等）。换检索后端只需换一个实现类，
 * 契约与调用方都不变。
 *
 * <p><b>知识库标识是检索的一等参数</b>：知识以知识库标识组织，
 * 检索接收「知识库标识 + 查询文本 + 条数上限」，
 * 返回带来源标识与元数据的文档集合。
 *
 * <p><b>入库契约</b>：{@link #ingest(String, KnowledgeDocument)} 接受内容与元数据，
 * 产生<b>可回溯的来源标识</b>；同一文档重复入库
 * SHALL 产生<b>可识别的更新</b>而非静默重复 ——
 * 实现以「同一来源标识覆盖更新」表达这一点，
 * 并以 {@link #ingestedSourceIds(String)} 暴露「当前生效的来源标识集合」，
 * 使重复入库可被识别。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface KnowledgeProvider {

    /**
     * 返回本后端的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识 ——
     * 智能体定义里不出现本标识；后端由部署配置决定。
     *
     * @return 后端标识；不可为空白
     */
    String id();

    /**
     * 判断本后端在当前环境是否可用。
     *
     * <p>spec 要求「声明了不可用的检索后端 → 装配期失败并指明后端不可用，
     * SHALL NOT 静默回退」。可用性判定因此必须<b>在装配期</b>发生，
     * 由能力在 {@code validate} 中调用本方法。
     *
     * @return 可用返回 {@code true}
     */
    boolean available();

    /**
     * 把一篇文档入库到指定知识库。
     *
     * <p>实现必须：
     * <ul>
     *   <li>生成（或沿用）<b>可回溯的来源标识</b>，并写入返回的文档；</li>
     *   <li>同一来源标识重复入库时<b>更新</b>而非新增副本，
     *       使该来源在库中始终只对应一份生效文档。</li>
     * </ul>
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param document    待入库文档；不可为 {@code null}
     * @return 入库后的文档（含实现确定的来源标识与元数据）
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws KnowledgeProviderException 入库失败时抛出（错误须可定位）
     */
    KnowledgeDocument ingest(String knowledgeId, KnowledgeDocument document);

    /**
     * 检索指定知识库中的文档。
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
     * @throws KnowledgeProviderException 检索失败时抛出
     */
    List<KnowledgeDocument> retrieve(String knowledgeId, String query, int topK);

    /**
     * 返回指定知识库中<b>当前生效</b>的来源标识集合。
     *
     * <p>本方法使「重复入库不产生静默重复」<b>可被识别</b>：
     * 同一来源标识重复入库后，集合中该标识仍只出现一次。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 当前生效的来源标识集合；知识库不存在时返回空集合
     * @throws IllegalArgumentException 知识库标识为空白时抛出
     */
    java.util.Set<String> ingestedSourceIds(String knowledgeId);

    /**
     * 知识检索后端的失败异常。
     *
     * <p><b>为什么是契约的一部分</b>：入库失败 SHALL 返回<b>可定位</b>的错误，
     * 检索失败 SHALL 能被能力捕获并降级。
     * 若异常类型是某个技术栈的异常类型，契约里就会出现技术栈类型，
     * 且「哪些错误可以降级、哪些是致命」将无从判断 ——
     * 能力只能靠猜异常类型来判断。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class KnowledgeProviderException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明知识库、操作与原因）
         */
        public KnowledgeProviderException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public KnowledgeProviderException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
