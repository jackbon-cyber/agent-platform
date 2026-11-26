package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.mcp.McpClientCapability;
import io.github.itaudio.agentplatform.core.capability.mcp.McpToolInvokerRegistry;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * MCP 工具调用端口的绑定器 —— 把 {@code orchestration.mcp} 端口接到
 * 能力侧的 MCP 工具调用入口。
 *
 * <p><b>直接绑定的原因</b>：
 * {@link McpToolInvokerPort} <b>继承自</b> {@link McpToolInvoker} ——
 * 端口契约本身就是能力侧契约的扩展，
 * 因此不需要契约桥接，只需要把实例登记到能力侧。
 *
 * <p><b>为什么落点是「调用器注册表」而不是「客户端工厂」</b>：
 * MCP 工具调用必须<b>经由</b>权限策略 → 限流 → 调用 → 审计这条唯一通路
 * （见 {@code McpToolInvoker} 契约）——
 * 直接把端口实现塞进客户端工厂，会绕过治理三件套，
 * 于是「配了端口的 MCP 调用不受权限约束」。
 * 登记到调用器注册表，能力装配时以它作为调用入口，治理链路完整。
 *
 * <p><b>能力侧标识</b>：直接使用端口实现标识（无前缀），
 * 例如 {@code orchestration.mcp.invoker}。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class McpToolInvokerPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "MCP 工具调用器注册表";

    /** 能力侧调用器注册表的类型 —— 端口绑定经它写入能力侧。 */
    public static final Class<McpToolInvokerRegistry> REGISTRY_TYPE = McpToolInvokerRegistry.class;

    @Override
    public String portId() {
        return McpToolInvokerPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(McpToolInvokerPort.PORT_ID);
    }

    @Override
    public Optional<PortBindingResult> bind(
            PortResolution resolution, PortBindingContext context) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("端口绑定上下文不能为空");
        }
        Optional<McpToolInvokerRegistry> registry = context.registry(McpToolInvokerRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            // 之所以不报错：能力侧是否装配 McpClientCapability 由定义决定，
            // 端口却是部署级的全局选择。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof McpToolInvokerPort invoker)) {
            throw new IllegalStateException(
                    "MCP 工具调用端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + McpToolInvokerPort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        McpToolInvokerRegistry target = registry.get();
        target.register(resolution.implementationId(), invoker);
        // 同时登记为<b>部署级默认调用器</b> ——
        // 端口实现的标识随部署选中的实现而变，
        // 能力装配期需要「取当前部署生效的那个」而非一个写死的标识。
        target.registerDeploymentDefault(invoker);
        return Optional.of(PortBindingResult.of(
                resolution, McpClientCapability.CAPABILITY_ID, BINDING_TARGET));
    }
}
