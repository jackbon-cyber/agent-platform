package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Map;

/**
 * 工具声明。
 *
 * @param id 工具标识
 * @param permissionPolicy 权限策略，取值 {@code ALLOW} / {@code DENY} / {@code REQUIRE_APPROVAL}
 * @param config 工具配置；缺省视为空配置
 */
public record ToolSpec(
        String id,
        String permissionPolicy,
        Map<String, Object> config) {

    /**
     * 规范化构造：{@code config} 缺省视为空配置。
     */
    @JsonCreator
    public ToolSpec {
        config = config == null ? Map.of() : Map.copyOf(config);
    }
}
