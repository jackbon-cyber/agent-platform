package io.github.itaudio.agentplatform.adapter.knowledge.http;

import java.util.List;
import java.util.Map;

/**
 * 检索服务客户端契约 —— adapter 内部的窄接口。
 *
 * <p><b>为什么要窄接口</b>：adapter 的公开 API 必须零框架类型、零第三方类型。
 * 用接口把「HTTP 细节」收敛在 adapter 内部，
 * 既让 {@link HttpKnowledgeProvider} 的构造注入可测试
 * （测试可注入假客户端，不必起真实服务），
 * 又不让 HTTP 类型出现在任何公开签名上。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface KnowledgeServiceClient {

    /**
     * 把一篇文档写入指定知识库。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param document    文档字段映射（含来源标识与内容）
     * @throws RetrievalClientException 写入失败时抛出
     */
    void index(String knowledgeId, Map<String, Object> document);

    /**
     * 检索指定知识库中的文档。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @param query       查询文本；不可为空白
     * @param topK        返回条数上限；必须为正整数
     * @return 命中的文档字段映射列表
     * @throws RetrievalClientException 检索失败时抛出
     */
    List<Map<String, Object>> search(String knowledgeId, String query, int topK);

    /**
     * 列举指定知识库中当前生效的来源标识。
     *
     * @param knowledgeId 知识库标识；不可为空白
     * @return 来源标识列表
     * @throws RetrievalClientException 列举失败时抛出
     */
    List<String> listSourceIds(String knowledgeId);

    /**
     * 检索服务客户端的失败异常。
     *
     * <p>只携带字符串信息，零技术栈类型。
     */
    class RetrievalClientException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息
         */
        public RetrievalClientException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息
         * @param cause   原因；可为空
         */
        public RetrievalClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
