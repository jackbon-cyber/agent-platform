package com.company.bj.agent.platform.runtime;

/**
 * 未绑定调用的调用端口实现 —— 默认实现。
 *
 * <p><b>为什么默认实现是「失败」而不是「空实现」</b>：
 * 若默认实现返回空串或静默成功，业务方会以为智能体跑过了，
 * 实际什么都没发生 —— 直到下游发现没有结果时才暴露。
 * 因此默认实现<b>明确失败</b>并给出可定位的消息：
 * 业务方若需要真实调用，定义自己的 {@link AgentInvoker} Bean 即可
 * （Starter 的自动配置以 {@code @ConditionalOnMissingBean} 让位）。
 *
 * <p><b>框架实现归 adapter</b>：真实调用需要框架类型，
 * 因此由 adapter 侧的实现承担；runtime 这里只提供契约与默认失败态。
 */
public final class UnboundAgentInvoker implements AgentInvoker {

    /**
     * 构造默认实现。
     */
    public UnboundAgentInvoker() {
    }

    @Override
    public InvocationResult invoke(String sessionId, String input) {
        return InvocationResult.failure(
                "智能体调用尚未绑定实现：当前运行时装配入口未注册 AgentInvoker，"
                        + "请定义自己的 AgentInvoker Bean（框架实现由 adapter 提供）");
    }
}
