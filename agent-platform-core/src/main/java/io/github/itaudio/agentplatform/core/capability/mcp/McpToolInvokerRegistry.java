package io.github.itaudio.agentplatform.core.capability.mcp;

import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MCP 工具调用器注册表 —— 平台侧的<b>调用器选择</b>逻辑。
 *
 * <p><b>为什么需要它</b>：
 * {@code orchestration.mcp} 端口的实现（如真实调用器、降级兜底器）
 * 在端口层被解析出来，而能力侧（{@code McpClientCapability}）
 * 需要一个「受控调用入口」——
 * 两者的契约（{@code McpToolInvokerPort} 继承 {@code McpToolInvoker}）一致，
 * 但实例要在能力装配时对号入座。
 * 本注册表就是那个对号入座的地方。
 *
 * <p><b>与 {@code McpToolGateway} 的分工</b>：
 * 网关是能力装配时构造的<b>受控调用通路</b>
 * （权限 → 限流 → 调用 → 审计），
 * 而本注册表持有的是<b>端口选中的调用器</b> ——
 * 网关可以委派给它，网关本身不是端口实现。
 *
 * <p><b>不可用即装配期失败，不静默回退</b>（与另两个注册表同构）：
 * {@link #resolve(String)} 在找不到指定调用器时抛
 * {@link IllegalStateException} 并指明不可用，
 * <b>不会</b>退回任意一个可用调用器。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link McpToolInvoker} 契约，
 * 不认任何具体的 MCP SDK 类型。
 */
public final class McpToolInvokerRegistry {

    /** 调用器标识 → 调用器实现。 */
    private final Map<String, McpToolInvoker> invokers = new LinkedHashMap<>();

    /**
     * 部署级默认调用器 —— 由端口绑定阶段写入。
     *
     * <p><b>为什么需要它</b>：
     * 端口实现的标识随部署选中的实现而变
     * （如 {@code orchestration.mcp.invoker}），
     * 能力装配期需要「取当前部署生效的那个」，
     * 而不是一个写死的标识。
     *
     * <p><b>为空表示未接入端口绑定</b>：
     * 此时调用经客户端发起，既有行为完全不变。
     */
    private volatile McpToolInvoker deploymentDefault;

    /**
     * 登记<b>部署级默认调用器</b> —— 端口绑定阶段写入。
     *
     * @param invoker 部署级默认调用器；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 调用器为 {@code null} 时抛出
     */
    public McpToolInvokerRegistry registerDeploymentDefault(McpToolInvoker invoker) {
        if (invoker == null) {
            throw new IllegalArgumentException("部署级默认 MCP 工具调用器不能为空");
        }
        this.deploymentDefault = invoker;
        return this;
    }

    /**
     * 返回部署级默认调用器。
     *
     * @return 部署级默认调用器；未接入端口绑定时返回空
     */
    public Optional<McpToolInvoker> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 注册一个 MCP 工具调用器。
     *
     * <p><b>为什么必须显式给标识</b>：
     * {@link McpToolInvoker} 契约<b>没有</b> {@code id()} 方法 ——
     * 标识由部署侧在注册时给出。
     *
     * @param invokerId 调用器标识；不可为空白
     * @param invoker   调用器实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public McpToolInvokerRegistry register(String invokerId, McpToolInvoker invoker) {
        if (invokerId == null || invokerId.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用器标识不能为空");
        }
        if (invoker == null) {
            throw new IllegalArgumentException("MCP 工具调用器不能为空");
        }
        invokers.put(invokerId, invoker);
        return this;
    }

    /**
     * 解析指定标识的 MCP 工具调用器。
     *
     * @param invokerId 调用器标识；不可为空白
     * @return 调用器实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 调用器未注册时抛出
     */
    public McpToolInvoker resolve(String invokerId) {
        if (invokerId == null || invokerId.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用器标识不能为空");
        }
        McpToolInvoker invoker = invokers.get(invokerId);
        if (invoker == null) {
            throw new IllegalStateException(
                    "配置的 MCP 工具调用器在当前环境不可用: " + invokerId
                            + "，已注册的可用调用器: " + invokers.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return invoker;
    }

    /**
     * 查找指定标识的 MCP 工具调用器，不抛异常。
     *
     * @param invokerId 调用器标识；不可为空白
     * @return 调用器实现；未注册时返回空
     */
    public Optional<McpToolInvoker> find(String invokerId) {
        if (invokerId == null || invokerId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(invokers.get(invokerId));
    }

    /**
     * 返回全部已注册的调用器标识。
     *
     * @return 调用器标识集合
     */
    public Set<String> registeredInvokerIds() {
        return Set.copyOf(invokers.keySet());
    }
}
