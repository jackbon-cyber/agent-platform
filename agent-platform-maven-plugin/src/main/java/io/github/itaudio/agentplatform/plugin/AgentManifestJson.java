package io.github.itaudio.agentplatform.plugin;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 描述清单的 JSON 读写。
 *
 * <p>清单以 JSON 落盘（{@code manifest.json}），供制品仓库与引用方解析。
 * 序列化采用<b>固定字段顺序</b>（Jackson 默认按声明顺序输出 record 组件），
 * 因此同一份清单两次序列化得到<b>逐字相同</b>的文本 ——
 * 这让「内容校验值随内容变化」的断言有意义：
 * 若序列化顺序不稳定，校验值会随序列化时机漂移。
 */
public final class AgentManifestJson {

    /** Jackson 映射器。 */
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private AgentManifestJson() {
    }

    /**
     * 把描述清单序列化为 JSON。
     *
     * @param manifest 描述清单
     * @return JSON 文本（缩进两格）
     */
    public static String write(AgentManifest manifest) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
        } catch (IOException exception) {
            throw new IllegalStateException("序列化描述清单失败", exception);
        }
    }

    /**
     * 从 JSON 反序列化描述清单。
     *
     * @param json JSON 文本
     * @return 描述清单
     * @throws IOException JSON 非法时抛出
     */
    public static AgentManifest read(String json) throws IOException {
        return MAPPER.readValue(json.getBytes(StandardCharsets.UTF_8), AgentManifest.class);
    }

    /**
     * 从 JSON 反序列化描述清单（不抛受检异常）。
     *
     * @param json JSON 文本
     * @return 描述清单
     * @throws IllegalStateException JSON 非法时抛出
     */
    public static AgentManifest readUnchecked(String json) {
        try {
            return read(json);
        } catch (IOException exception) {
            throw new IllegalStateException("反序列化描述清单失败", exception);
        }
    }
}
