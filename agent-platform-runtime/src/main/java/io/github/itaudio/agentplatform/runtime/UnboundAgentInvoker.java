package io.github.itaudio.agentplatform.runtime;

import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;

/**
 * 未绑定调用实现 —— 明确失败，**不**静默返回空结果。
 *
 * <p><b>为什么要有这个实现</b>：若默认实现返回空串或静默成功，
 * 业务方会以为智能体跑过了，实际什么都没发生 ——
 * 直到下游发现没有结果时才暴露。因此它<b>明确失败</b>并给出可定位的消息。
 *
 * <p><b>它已不是平台的默认实现</b>：server 与 starter 的默认 Bean
 * 现为真实调用实现。本类保留为「调用方未定义自己的实现」时的显式占位 ——
 * 它符合规格对未绑定实现的豁免条款（明确标注为未绑定，且调用方已被告知）。
 *
 * <p><b>框架实现归 adapter</b>：真实调用需要框架类型，
 * 因此由 adapter 侧的实现承担；本模块这里只提供契约与默认失败态。
 */
public final class UnboundAgentInvoker implements AgentInvoker {

    /**
     * 构造未绑定实现。
     */
    public UnboundAgentInvoker() {
    }

    @Override
    public InvocationResult invoke(AgentHandle agent, String sessionId, String input) {
        return InvocationResult.failure(
                "智能体调用尚未绑定实现：当前运行时装配入口未注册 AgentInvoker，"
                        + "请定义自己的 AgentInvoker Bean（框架实现由 adapter 提供）");
    }
}
