package io.github.itaudio.agentplatform.spi.capability;

import java.util.Map;

/**
 * 能力配置，不依赖任何特定框架类型。
 */
public interface CapabilityConfig {

    Map<String, Object> options();

    default String option(String key) {
        Object value = options().get(key);
        return value == null ? null : String.valueOf(value);
    }
}
