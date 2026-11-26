package io.github.itaudio.agentplatform.adapter.mcp;

import java.util.List;
import java.util.Map;

/**
 * MCP 客户端的 JSON 编解码契约 —— 把 JSON-RPC 细节收敛在 adapter 内部。
 *
 * <p><b>为什么要抽象</b>：MCP 协议走 JSON-RPC 2.0，请求与响应都是 JSON。
 * 若把 JSON 解析散落在客户端实现里，测试就需要引入 JSON 库依赖；
 * 抽象成接口后，测试可注入轻量替身，adapter 的公开 API 也不出现 JSON 库类型。
 *
 * <p><b>零第三方依赖</b>：本接口只用 JDK 类型。
 */
public interface McpJsonCodec {

    /**
     * 编码一个 JSON-RPC 请求。
     *
     * @param id     请求标识
     * @param method 方法名
     * @param params 方法参数
     * @return JSON 文本
     */
    String encodeRequest(long id, String method, Map<String, Object> params);

    /**
     * 编码一条 JSON-RPC <b>通知</b> —— 无 id、无响应。
     *
     * <p>通知与请求的区别是协议要求：通知不期待响应。
     * 若通知带上 id，客户端会误以为要等一条响应。
     *
     * @param method 方法名
     * @param params 方法参数
     * @return JSON 文本
     */
    String encodeNotification(String method, Map<String, Object> params);

    /**
     * 解码 JSON-RPC 响应。
     *
     * @param json JSON 文本
     * @return 响应体映射；解析失败时抛出
     */
    Map<String, Object> decodeResponse(String json);

    /**
     * 解码工具清单 —— 从 {@code tools/list} 的响应中取出工具数组。
     *
     * @param json JSON 文本
     * @return 工具数组（每项是「name」/「description」/「inputSchema」的映射）
     */
    List<Map<String, Object>> decodeTools(String json);

    /**
     * 解码工具调用结果 —— 从 {@code tools/call} 的响应中取出结果内容。
     *
     * @param json JSON 文本
     * @return 结果映射（含 {@code content} 与 {@code isError}）
     */
    Map<String, Object> decodeToolResult(String json);
}
