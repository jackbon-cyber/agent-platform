package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Map;

/**
 * 能力声明。
 *
 * @param id 能力标识，取值见 {@link CapabilityConfigSchema#CAPABILITY_IDS}
 * @param config 该能力的配置项；缺省视为空配置
 */
public record CapabilitySpec(
        String id,
        Map<String, Object> config) {

    /**
     * 规范化构造：{@code config} 缺省视为空配置。
     */
    @JsonCreator
    public CapabilitySpec {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}
