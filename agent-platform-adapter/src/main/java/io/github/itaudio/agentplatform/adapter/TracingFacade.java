package io.github.itaudio.agentplatform.adapter;

import io.agentscope.core.tracing.OtelTracingMiddleware;

/**
 * 追踪门面 —— 创建并挂载框架的 OpenTelemetry 追踪中间件。
 *
 * <p><b>职责边界（R-T4-2）</b>：框架的 {@code OtelTracingMiddleware} 已经产出
 * 三层 span（{@code invoke_agent} / {@code chat} / {@code execute_tool}）
 * 与 GenAI 语义约定属性（含输入输出 token、缓存读写 token、工具名与调用标识）。
 * 平台<b>不重复实现</b>这些内容 —— 本门面只负责把框架中间件挂到构建器上；
 * 平台侧补充的三个运行链路属性（{@code agent.tenant_id} /
 * {@code agent.spec_version} / {@code agent.capabilities}）由
 * {@code JsonlTraceWriter} 在落盘时附加，不经由本门面。
 *
 * <p><b>框架类型不出现在本类的公开签名上</b>。
 */
public final class TracingFacade {

    private TracingFacade() {
    }

    /**
     * 把框架的追踪中间件挂到给定的构建器上。
     *
     * <p>幂等：同一构建器重复调用只挂载一次中间件。
     *
     * @param builder 平台侧构建器
     * @return 当前构建器
     * @throws IllegalArgumentException 构建器为 {@code null} 时抛出
     */
    public static HarnessAgentBuilder apply(HarnessAgentBuilder builder) {
        if (builder == null) {
            throw new IllegalArgumentException("构建器不能为空");
        }
        if (builder.tracingAttached()) {
            return builder;
        }
        builder.attachMiddleware(new OtelTracingMiddleware());
        return builder;
    }
}
