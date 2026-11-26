package io.github.itaudio.agentplatform.spi.mcp;

/**
 * MCP 工具的描述 —— 工具标识、名称、描述与带前缀的调用名。
 *
 * <p><b>为什么区分「原名」与「调用名」</b>：spec 要求
 * 「平台 SHALL 支持为 MCP 工具添加命名空间前缀，避免与其他来源的工具重名」
 * 且「调用时使用带前缀的名称」。
 * 因此同一个工具有两个名字：
 * <ul>
 *   <li>{@link #name()} —— 服务器提供的原始工具名；</li>
 *   <li>{@link #qualifiedName()} —— 平台注册与调用时使用的名字
 *       （带命名空间前缀）。</li>
 * </ul>
 * 混淆两者会导致「前缀生效了但调用仍用原名」这类半生效状态。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型。
 *
 * @param toolId        工具标识（在所属服务器内唯一）
 * @param name          服务器提供的原始工具名
 * @param description   工具描述（供模型理解能力；可为空串）
 * @param qualifiedName 平台注册与调用时使用的名字（带命名空间前缀）
 * @param serverName    所属 MCP 服务器名称
 */
public record McpToolDescriptor(
        String toolId,
        String name,
        String description,
        String qualifiedName,
        String serverName) {

    /**
     * 规范化构造：必填字段校验，描述缺省为空串。
     *
     * @throws IllegalArgumentException 工具标识、原始名或调用名为空时抛出
     */
    public McpToolDescriptor {
        if (toolId == null || toolId.isBlank()) {
            throw new IllegalArgumentException("MCP 工具标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("MCP 工具名称不能为空");
        }
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具的调用名不能为空");
        }
        toolId = toolId.trim();
        name = name.trim();
        qualifiedName = qualifiedName.trim();
        description = description == null ? "" : description;
        serverName = serverName == null ? "" : serverName.trim();
    }

    /**
     * 返回该工具的调用名 —— 与 {@link #qualifiedName()} 同值。
     *
     * <p><b>为什么加这个方法</b>：调用方读「调用时用哪个名字」时，
     * 一个语义明确的方法名比一个需要在文档里查语义的字段名更难用错。
     *
     * @return 调用名
     */
    public String invocationName() {
        return qualifiedName;
    }
}
