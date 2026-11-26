package io.github.itaudio.agentplatform.adapter.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 Jackson 的 MCP JSON 编解码实现。
 *
 * <p><b>为什么不直接用 Jackson 写客户端</b>：编解码抽成接口后，
 * MCP 客户端的测试可以注入轻量替身，不必依赖真实 HTTP 服务，
 * 也不必把 JSON 库类型泄进客户端的公开签名。
 *
 * <p><b>JSON-RPC 2.0</b>：请求形如
 * {@code {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}}；
 * 响应形如 {@code {"jsonrpc":"2.0","id":1,"result":{...}}} 或
 * {@code {"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"..."}}}。
 *
 * <p><b>第三方类型不出现在公开签名上</b>：Jackson 类型只出现在本类的私有字段与
 * 局部变量中，公开方法只用 JDK 类型。
 */
public final class JacksonMcpJsonCodec implements McpJsonCodec {

    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;

    /**
     * 以默认序列化器创建。
     */
    public JacksonMcpJsonCodec() {
        this(new ObjectMapper());
    }

    /**
     * 以给定序列化器创建。
     *
     * @param objectMapper JSON 序列化器；不可为 {@code null}
     * @throws IllegalArgumentException 序列化器为 {@code null} 时抛出
     */
    public JacksonMcpJsonCodec(ObjectMapper objectMapper) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("JSON 序列化器不能为空");
        }
        this.objectMapper = objectMapper;
    }

    @Override
    public String encodeRequest(long id, String method, Map<String, Object> params) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("method", method);
        payload.put("params", params == null ? Map.of() : params);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("MCP 请求编码失败: " + method, exception);
        }
    }

    @Override
    public String encodeNotification(String method, Map<String, Object> params) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jsonrpc", "2.0");
        payload.put("method", method);
        payload.put("params", params == null ? Map.of() : params);
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("MCP 通知编码失败: " + method, exception);
        }
    }

    @Override
    public Map<String, Object> decodeResponse(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("MCP 响应为空");
        }
        try {
            Map<String, Object> decoded =
                    objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
                    });
            Object error = decoded.get("error");
            if (error instanceof Map<?, ?> errorMap) {
                Object message = errorMap.get("message");
                throw new IllegalStateException(
                        "MCP 服务器返回错误: " + (message == null ? errorMap : message));
            }
            return decoded;
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("MCP 响应解码失败", exception);
        }
    }

    @Override
    public List<Map<String, Object>> decodeTools(String json) {
        Map<String, Object> response = decodeResponse(json);
        Object result = response.get("result");
        if (!(result instanceof Map<?, ?> resultMap)) {
            return List.of();
        }
        Object tools = resultMap.get("tools");
        if (!(tools instanceof List<?> toolList)) {
            return List.of();
        }
        List<Map<String, Object>> decoded = new ArrayList<>(toolList.size());
        for (Object entry : toolList) {
            if (entry instanceof Map<?, ?> toolMap) {
                Map<String, Object> normalized = new LinkedHashMap<>();
                toolMap.forEach((key, value) -> normalized.put(String.valueOf(key), value));
                decoded.add(normalized);
            }
        }
        return List.copyOf(decoded);
    }

    @Override
    public Map<String, Object> decodeToolResult(String json) {
        Map<String, Object> response = decodeResponse(json);
        Object result = response.get("result");
        if (!(result instanceof Map<?, ?> resultMap)) {
            return Map.of();
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        resultMap.forEach((key, value) -> normalized.put(String.valueOf(key), value));

        // content 可能是字符串，也可能是 [{type,text}] 数组 ——
        // 两种形态都要能读出文本，否则「调用成功但内容为空」。
        Object content = normalized.get("content");
        if (content instanceof List<?> contentList) {
            StringBuilder text = new StringBuilder();
            for (Object item : contentList) {
                if (item instanceof Map<?, ?> itemMap) {
                    Object itemText = itemMap.get("text");
                    if (itemText != null) {
                        if (text.length() > 0) {
                            text.append("\n");
                        }
                        text.append(itemText);
                    }
                } else if (item != null) {
                    if (text.length() > 0) {
                        text.append("\n");
                    }
                    text.append(item);
                }
            }
            normalized.put("text", text.toString());
        } else if (content != null && !normalized.containsKey("text")) {
            normalized.put("text", String.valueOf(content));
        } else if (!normalized.containsKey("text")) {
            normalized.put("text", "");
        }
        return normalized;
    }
}
