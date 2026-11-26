package io.github.itaudio.agentplatform.adapter.knowledge.http;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;

/**
 * 基于 Jackson 的检索服务 JSON 编解码器 —— 生产装配使用的默认实现。
 *
 * <p><b>为什么补这个实现</b>：
 * {@link RetrievalServiceClient} 需要一个 {@link JsonCodec} 才能实例化，
 * 而此前 adapter 里只有测试夹具提供它 ——
 * 那意味着「切到远程检索服务」这条路径在生产上<b>无法装配</b>。
 * 契约测试能过，却没有人能在真实部署里用起来。
 *
 * <p><b>为什么仍保留接口</b>：
 * 接口让 adapter 的公开 API 不出现第三方类型，
 * 测试仍可注入假编解码器而不必起真实服务。
 * 本类只是<b>其中一个</b>实现，不是唯一形态。
 *
 * <p><b>零第三方类型外泄</b>：本类的公开签名只用 JDK 类型；
 * {@code ObjectMapper} 只作为私有字段持有。
 */
public final class JacksonRetrievalJsonCodec implements JsonCodec {

    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;

    /**
     * 以默认序列化器创建。
     */
    public JacksonRetrievalJsonCodec() {
        this(new ObjectMapper());
    }

    /**
     * 以指定序列化器创建。
     *
     * @param objectMapper JSON 序列化器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public JacksonRetrievalJsonCodec(ObjectMapper objectMapper) {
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
            throw new IllegalStateException("检索服务请求编码失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<Map<String, Object>> decodeDocuments(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Map<String, Object>> documents = objectMapper.readValue(
                    json, new TypeReference<List<Map<String, Object>>>() {
                    });
            return documents == null ? List.of() : List.copyOf(documents);
        } catch (Exception exception) {
            throw new IllegalStateException("检索服务响应解码失败: " + exception.getMessage(), exception);
        }
    }
}
