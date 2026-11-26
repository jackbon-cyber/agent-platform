package io.github.itaudio.agentplatform.adapter.mcp;

import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import java.util.LinkedHashMap;
import java.util.Map;
import reactor.core.publisher.Mono;

/**
 * 框架侧的 MCP 工具适配 —— 把平台契约接到框架的 {@code AgentTool} 上。
 *
 * <p><b>工具名即调用名</b>：{@link #getName()} 返回
 * {@link McpToolDescriptor#qualifiedName()}（带命名空间前缀）——
 * 「模型看得见的名字」与「平台调用时用的名字」因此<b>必然一致</b>，
 * 不存在「注册了带前缀的名字、模型却按原名调用」的错位。
 *
 * <p><b>框架类型出现在公开签名上 —— 这是它的角色，不是漏洞</b>：
 * 本类实现框架的 {@link AgentTool} 接口，
 * 而框架接口的方法签名由框架定死
 * （{@code callAsync} 返回框架的 {@code Mono<ToolResultBlock>}），
 * 可见性降不了。框架桥接类<b>就是</b>框架类型的合法出口。
 *
 * <p>但「是桥接」<b>不等于</b>「可以顺手带出第三方 SDK」：
 * 本类除框架类型外<b>不得</b>出现任何第三方技术栈类型，
 * 也<b>不得</b>有返回 {@code Object} 的公开方法 ——
 * 这两条由 {@code AdapterBoundaryTest} 的「框架桥接类型」守护强制。
 *
 * <p><b>调用链</b>：框架工具被调用 → {@link McpToolInvoker#invoke} →
 * 权限策略 → 速率限制 → MCP 服务器 → 审计记录。
 * 三条治理约束在 core 侧的网关内完成，本类只做<b>形状转换</b>。
 */
public final class McpFrameworkTool implements AgentTool {

    /** 工具描述。 */
    private final McpToolDescriptor descriptor;

    /** 工具调用器 —— 承载权限、限流与审计。 */
    private final McpToolInvoker invoker;

    /**
     * 构造框架侧 MCP 工具。
     *
     * @param descriptor 工具描述；不可为 {@code null}
     * @param invoker   工具调用器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public McpFrameworkTool(McpToolDescriptor descriptor, McpToolInvoker invoker) {
        if (descriptor == null) {
            throw new IllegalArgumentException("MCP 工具描述不能为空");
        }
        if (invoker == null) {
            throw new IllegalArgumentException("MCP 工具调用器不能为空");
        }
        this.descriptor = descriptor;
        this.invoker = invoker;
    }

    @Override
    public String getName() {
        return descriptor.qualifiedName();
    }

    @Override
    public String getDescription() {
        String description = descriptor.description();
        return description.isEmpty()
                ? "MCP 工具 " + descriptor.qualifiedName() + "（来自服务器 " + descriptor.serverName() + "）"
                : description;
    }

    @Override
    public Map<String, Object> getParameters() {
        // MCP 工具的参数定义由服务器提供；平台侧未解析到定义时给出空对象 schema ——
        // 参数非法由服务器侧裁决，平台不臆造参数结构。
        Map<String, Object> properties = new LinkedHashMap<>();
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        return schema;
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        Map<String, Object> arguments = param == null ? Map.of() : param.getInput();
        try {
            var result = invoker.invoke(descriptor.qualifiedName(), arguments);
            if (result.isError()) {
                return Mono.just(ToolResultBlock.error(result.content()));
            }
            return Mono.just(ToolResultBlock.text(result.content()));
        } catch (RuntimeException failure) {
            // 限流与调用异常都以错误形状返回 —— 失败必须让模型与审计看见，
            // 不能被下游当作正常工具输出消费掉。
            return Mono.just(ToolResultBlock.error(
                    failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage()));
        }
    }

    /**
     * 返回该工具对应的平台侧描述。
     *
     * @return 工具描述
     */
    public McpToolDescriptor descriptor() {
        return descriptor;
    }
}
