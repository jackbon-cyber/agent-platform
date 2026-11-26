package io.github.itaudio.agentplatform.adapter.memory.mem0;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

/**
 * 基于 Jackson 的 mem0 JSON 编解码器 —— 生产装配使用的默认实现。
 *
 * <p><b>为什么补这个实现</b>：
 * {@link Mem0SemanticHttpClient} 需要一个 {@link JsonCodec} 才能实例化，
 * 而此前 adapter 里只有测试夹具提供它 ——
 * 那意味着「切到远程 mem0 语义记忆」这条路径在生产上<b>无法装配</b>。
 *
 * <p><b>为什么单独一个类而不是复用检索服务的那个</b>：
 * 两个 {@code JsonCodec} 是<b>各自独立的嵌套契约</b>，
 * 方法名不同（{@code decodeDocuments} 与 {@code decodeEntries}），
 * 语义也不同 —— 检索服务返回文档、mem0 返回记忆条目。
 * 让一个类同时实现两个接口会暗示它们可以互换，而那不是事实。
 *
 * <p><b>零第三方类型外泄</b>：本类的公开签名只用 JDK 类型。
 */
public final class JacksonMem0JsonCodec implements Mem0SemanticHttpClient.JsonCodec {

    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;

    /**
     * 以默认序列化器创建。
     */
    public JacksonMem0JsonCodec() {
        this(new ObjectMapper());
    }

    /**
     * 以指定序列化器创建。
     *
     * @param objectMapper JSON 序列化器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public JacksonMem0JsonCodec(ObjectMapper objectMapper) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("JSON 序列化器不能为空");
        }
        this.objectMapper = objectMapper;
    }

    @Override
    public String encode(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("mem0 请求编码失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<Map<String, Object>> decodeEntries(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> entries = objectMapper.readValue(
                    json, new TypeReference<List<Map<String, Object>>>() {
                    });
            return entries == null ? List.of() : List.copyOf(entries);
        } catch (Exception exception) {
            throw new IllegalStateException("mem0 响应解码失败: " + exception.getMessage(), exception);
        }
    }
}
