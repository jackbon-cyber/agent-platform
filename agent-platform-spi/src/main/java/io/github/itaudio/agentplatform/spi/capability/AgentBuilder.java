package io.github.itaudio.agentplatform.spi.capability;

/**
 * SPI 层智能体构建门面，由 adapter 层提供框架实现。
 *
 * <p><b>零框架依赖约束</b>：本接口不得出现任何 {@code io.agentscope.*} 类型，
 * 也不得提供任何可用于取回框架对象的擦除访问器 ——
 * 那样做等于在 SPI 上开一道绕过隔离层的门，使框架类型得以越过边界。
 */
public interface AgentBuilder {

    AgentBuilder name(String name);

    AgentBuilder sysPrompt(String sysPrompt);

    AgentBuilder model(String model);

    AgentBuilder tool(String toolId, CapabilityConfig config);
}
