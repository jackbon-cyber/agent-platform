package com.company.bj.agent.platform.adapter;

import com.company.bj.agent.platform.spi.capability.AgentHandle;
import io.agentscope.harness.agent.HarnessAgent;

/**
 * 框架智能体的平台侧句柄实现 —— 把 {@link HarnessAgent} 关进实现类内部。
 *
 * <p>先前版本以 {@link Object}（类型擦除）返回框架智能体：
 * 调用方能拿到一个「说不清是什么」的对象并自行强转回框架类型 ——
 * 那正是适配边界要消灭的漏洞。
 * 本实现改为实现平台侧的 {@link AgentHandle} 契约，
 * 框架智能体只作为私有字段存在，公开 API 上只出现平台类型。
 */
final class FrameworkAgentHandle implements AgentHandle {

    /** 框架智能体；可为 {@code null}（无框架实现）。 */
    private final HarnessAgent agent;

    /**
     * 构造句柄。
     *
     * @param agent 框架智能体；可为 {@code null}
     */
    FrameworkAgentHandle(HarnessAgent agent) {
        this.agent = agent;
    }

    @Override
    public boolean available() {
        return agent != null;
    }

    @Override
    public String name() {
        return agent == null ? "" : agent.getName();
    }

    @Override
    public String description() {
        return agent == null ? "" : agent.getDescription();
    }
}
