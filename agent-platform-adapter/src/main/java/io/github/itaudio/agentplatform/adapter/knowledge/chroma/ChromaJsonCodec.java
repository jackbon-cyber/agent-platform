package io.github.itaudio.agentplatform.adapter.knowledge.chroma;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 基于 Jackson 的 Chroma JSON 编解码器。
 *
 * <p><b>为什么用 Jackson 而不是手写扫描</b>：
 * Chroma 的查询响应是<b>嵌套数组</b>形态
 * （{@code documents} 是「数组的数组」，{@code metadatas} 同理），
 * 手写扫描器要正确处理「数组里套数组」与「空数组」两类边界，
 * 极易写出一份「大多数时候对」的解析器。
 * Jackson 已在 adapter 模块内（用于 MCP 客户端），
 * 复用它不扩大依赖面。
 *
 * <p><b>第三方类型不出现在公开签名上</b>：
 * Jackson 类型只出现在本类的私有字段与局部变量中，
 * 公开方法只用 JDK 类型。
 */
public final class ChromaJsonCodec {

    /** JSON 序列化器。 */
    private final ObjectMapper objectMapper;

    /**
     * 以默认序列化器创建。
     */
    public ChromaJsonCodec() {
        this(new ObjectMapper());
    }

    /**
     * 以给定序列化器创建。
     *
     * @param objectMapper JSON 序列化器；不可为 {@code null}
     * @throws IllegalArgumentException 序列化器为 {@code null} 时抛出
     */
    public ChromaJsonCodec(ObjectMapper objectMapper) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("JSON 序列化器不能为空");
        }
        this.objectMapper = objectMapper;
    }

    /**
     * 把对象编码为 JSON 文本。
     *
     * @param payload 待编码的对象
     * @return JSON 文本
     * @throws ChromaClientException 编码失败时抛出
     */
    public String encode(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new ChromaHttpClient.ChromaClientException(
                    "Chroma 请求编码失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 把 JSON 文本解码为对象映射。
     *
     * @param json JSON 文本
     * @return 对象映射；解析失败时抛出
     * @throws ChromaClientException 解析失败时抛出
     */
    public Map<String, Object> decodeObject(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception exception) {
            throw new ChromaHttpClient.ChromaClientException(
                    "Chroma 响应解析失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 从 Chroma 的列式查询响应中还原出行式命中列表。
     *
     * <p><b>为什么逐列容错</b>：
     * Chroma 的响应里 {@code documents} / {@code metadatas} / {@code distances}
     * 都是「可选包含」字段 —— 客户端没在 {@code include} 里请求它，服务端就不返回它。
     * 缺列时返回空列表而不是抛异常，
     * 让「按最短列截断」的组装逻辑去决定实际产出多少条。
     *
     * @param json 查询响应 JSON 文本
     * @return 命中列表
     * @throws ChromaClientException 解析失败时抛出
     */
    public List<ChromaHit> decodeHits(String json) {
        Map<String, Object> body = decodeObject(json);
        List<String> ids = readStringColumn(body, "ids");
        List<String> documents = readStringColumn(body, "documents");
        List<Double> distances = readDoubleColumn(body, "distances");
        return ChromaHit.assemble(ids, documents, distances);
    }

    /**
     * 读取一列字符串。
     *
     * <p>Chroma 的列是「数组的数组」（外层是查询条数，内层是列内容），
     * 本端口只发起<b>单条</b>向量查询，因此取内层第一项。
     *
     * @param body 响应体
     * @param key  列名
     * @return 列内容；该列缺失时返回空列表
     */
    private static List<String> readStringColumn(Map<String, Object> body, String key) {
        Object column = body.get(key);
        if (!(column instanceof List<?> rows) || rows.isEmpty()) {
            return List.of();
        }
        Object firstRow = rows.get(0);
        if (!(firstRow instanceof List<?> values)) {
            return List.of();
        }
        List<String> column0 = new ArrayList<>(values.size());
        for (Object value : values) {
            column0.add(value == null ? "" : String.valueOf(value));
        }
        return column0;
    }

    /**
     * 读取一列数值。
     *
     * @param body 响应体
     * @param key  列名
     * @return 列内容；该列缺失时返回空列表
     */
    private static List<Double> readDoubleColumn(Map<String, Object> body, String key) {
        Object column = body.get(key);
        if (!(column instanceof List<?> rows) || rows.isEmpty()) {
            return List.of();
        }
        Object firstRow = rows.get(0);
        if (!(firstRow instanceof List<?> values)) {
            return List.of();
        }
        List<Double> column0 = new ArrayList<>(values.size());
        for (Object value : values) {
            column0.add(value instanceof Number number ? number.doubleValue() : 0.0d);
        }
        return column0;
    }
}
