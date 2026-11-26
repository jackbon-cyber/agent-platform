package io.github.itaudio.agentplatform.spi.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台作为 MCP 服务端时，对外暴露的一个工具的参数定义。
 *
 * <p><b>用途</b>：spec 要求
 * 「注册的工具缺少参数定义或参数定义格式非法 → 注册被拒绝并给出可定位的错误」。
 * 本 record 是<b>参数定义的契约形态</b> —— 平台侧校验它、adapter 侧据此生成
 * JSON Schema，两侧对「什么算合法参数定义」有同一份理解。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型 —— 不出现任何 JSON Schema 库类型。
 *
 * @param name        工具名；不可为空白
 * @param description 工具描述；可为空串
 * @param parameters  参数定义（JSON Schema 形态的对象 schema）；不可为 {@code null}
 */
public record McpServerToolDefinition(
        String name,
        String description,
        Map<String, Object> parameters) {

    /** 参数定义中承载参数名到其定义的键名（JSON Schema 形态）。 */
    public static final String PROPERTIES_SCHEMA_KEY = "properties";

    /** 参数定义中承载 schema 类型的键名。 */
    public static final String TYPE_SCHEMA_KEY = "type";

    /**
     * 规范化构造：校验必填字段并冻结参数定义。
     *
     * @throws IllegalArgumentException 工具名为空或参数定义为 {@code null} 时抛出
     */
    public McpServerToolDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("MCP 服务端工具名不能为空");
        }
        name = name.trim();
        description = description == null ? "" : description;
        if (parameters == null) {
            throw new IllegalArgumentException(
                    "MCP 服务端工具 " + name + " 缺少参数定义（parameters 不能为空）");
        }
        parameters = Map.copyOf(parameters);
    }

    /**
     * 返回该工具的参数名清单。
     *
     * @return 参数名列表；无参数时返回空列表
     */
    public List<String> parameterNames() {
        Object properties = parameters.get(PROPERTIES_SCHEMA_KEY);
        if (!(properties instanceof Map<?, ?> propertiesMap)) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        propertiesMap.keySet().forEach(key -> names.add(String.valueOf(key)));
        return List.copyOf(names);
    }

    /**
     * 返回该工具的参数定义的浅拷贝视图。
     *
     * @return 参数定义映射
     */
    public Map<String, Object> parameterView() {
        return new LinkedHashMap<>(parameters);
    }
}
