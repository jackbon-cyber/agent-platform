package com.company.bj.agent.platform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Map;

/**
 * 外部集成服务器声明。
 *
 * <p>描述智能体需要连接的外部集成（如 MCP 服务器）。允许声明多个集成。
 */
public record IntegrationSpec(
        String id,
        String type,
        String endpoint,
        Boolean enabled,
        Map<String, Object> config) {

    /**
     * 规范化构造：{@code enabled} 缺省视为启用，{@code config} 缺省视为空配置。
     */
    @JsonCreator
    public IntegrationSpec {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        config = config == null ? Map.of() : Map.copyOf(config);
    }

    /**
     * 构造一个启用的集成声明。
     *
     * @param id 集成标识
     * @param type 集成类型，如 {@code mcp}
     * @param endpoint 端点地址
     * @param config 差异化配置
     * @return 集成声明
     */
    public static IntegrationSpec of(String id, String type, String endpoint, Map<String, Object> config) {
        return new IntegrationSpec(id, type, endpoint, Boolean.TRUE, config);
    }

    /**
     * 规范化：{@code enabled} 为 null 时视为启用，{@code config} 为 null 时视为空配置。
     *
     * @return 字段齐备的集成声明
     */
    public IntegrationSpec normalized() {
        return new IntegrationSpec(id, type, endpoint, enabled, config);
    }
}
