package io.github.itaudio.agentplatform.adapter.orchestration.mcp;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.orchestration.McpArgumentValidation;
import io.github.itaudio.agentplatform.spi.orchestration.McpToolInvokerPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 兜底 MCP 工具调用器 —— 第 9 层的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「测试替身」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * MCP 服务器不可用时（离线演示、服务器故障），
 * 工具调用链路仍然跑得通，返回一个<b>确定的失败结果</b>而不是把异常抛给业务方。
 *
 * <p><b>为什么兜底实现返回「失败结果」而不是抛异常</b>：
 * MCP 工具调用的结果<b>本来就有成功与失败两种</b>，
 * 失败结果会回到模型那里让模型换一种做法。
 * 抛异常则会让整条链路崩掉 ——
 * 降级的意义恰恰是「让服务继续可用」。
 *
 * <p><b>为什么工具清单为空是诚实的</b>：
 * 没有连上任何服务器，就<b>确实</b>没有任何可用工具 ——
 * 谎报一批工具会让模型去调用不存在的工具。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与平台契约类型。
 */
public final class FallbackMcpToolInvoker implements McpToolInvokerPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_MCP_FALLBACK;

    /** 端口标识。 */
    public static final String PORT_ID = McpToolInvokerPort.PORT_ID;

    /** 兜底服务器名称。 */
    public static final String FALLBACK_SERVER_NAME = "degraded";

    /** 默认失败说明。 */
    public static final String DEFAULT_FAILURE_MESSAGE = "MCP 服务当前不可用，工具未执行";

    /** 失败说明。 */
    private final String failureMessage;

    /**
     * 以默认失败说明创建。
     */
    public FallbackMcpToolInvoker() {
        this(DEFAULT_FAILURE_MESSAGE);
    }

    /**
     * 以指定失败说明创建。
     *
     * @param failureMessage 失败说明；不可为空白
     * @throws IllegalArgumentException 失败说明为空白时抛出
     */
    public FallbackMcpToolInvoker(String failureMessage) {
        if (failureMessage == null || failureMessage.isBlank()) {
            throw new IllegalArgumentException("降级失败说明不能为空");
        }
        this.failureMessage = failureMessage;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public List<McpToolDescriptor> discoverTools() {
        // 没有连上任何服务器 —— 确实没有任何可用工具。
        // 谎报一批工具会让模型去调用不存在的工具。
        return List.of();
    }

    @Override
    public List<McpToolDescriptor> tools() {
        return discoverTools();
    }

    @Override
    public McpArgumentValidation validateArguments(
            String qualifiedName, Map<String, Object> arguments) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        // 兜底实现不校验参数 ——
        // 没有工具可调用，参数校验没有对象；
        // 参数问题应在工具真正可用时才暴露。
        return McpArgumentValidation.accepted(qualifiedName.trim());
    }

    @Override
    public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
        return invoke(qualifiedName, arguments, Duration.ofSeconds(30));
    }

    @Override
    public McpToolResult invoke(
            String qualifiedName, Map<String, Object> arguments, Duration timeout) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("MCP 工具调用超时不能为空");
        }
        return McpToolResult.failure(
                failureMessage + "（工具 " + qualifiedName.trim() + "）",
                FALLBACK_SERVER_NAME);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_TIMEOUT, "false"));
    }
}
