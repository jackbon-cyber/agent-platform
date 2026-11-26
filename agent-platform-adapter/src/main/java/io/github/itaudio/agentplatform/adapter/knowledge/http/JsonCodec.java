package io.github.itaudio.agentplatform.adapter.knowledge.http;

import java.util.List;
import java.util.Map;

/**
 * JSON 编解码器 —— 把 JSON 细节收敛在 adapter 内部。
 *
 * <p>用接口而非直接依赖某个 JSON 库，是为了让 adapter 的公开 API
 * 不出现第三方类型，同时让测试能注入假编解码器而不必起真实服务。
 *
 * <p><b>零第三方依赖</b>：本接口只用 JDK 类型。
 */
public interface JsonCodec {

    /**
     * 编码为 JSON 文本。
     *
     * @param payload 待编码的对象
     * @return JSON 文本
     */
    String encode(Map<String, Object> payload);

    /**
     * 解码文档列表。
     *
     * @param json JSON 文本
     * @return 文档字段映射列表；无文档时返回空列表
     */
    List<Map<String, Object>> decodeDocuments(String json);
}
