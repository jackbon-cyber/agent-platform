package com.company.bj.agent.platform.spi.capability;

import com.company.bj.agent.platform.spec.AgentSpec;

/**
 * 能力注册表，按智能体定义装配已注册能力。
 */
public interface CapabilityRegistry {

    void register(AgentCapability capability);

    CapabilityAssembly assemble(AgentSpec spec, CapabilityContext context);
}
