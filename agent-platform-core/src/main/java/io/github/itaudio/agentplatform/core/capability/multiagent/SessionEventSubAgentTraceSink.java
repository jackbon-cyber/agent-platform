package io.github.itaudio.agentplatform.core.capability.multiagent;

import io.github.itaudio.agentplatform.core.capability.tracing.SessionEvent;
import io.github.itaudio.agentplatform.core.capability.tracing.SessionEventStream;
import io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink;

/**
 * 子智能体留痕出口 —— 把派发事实投递到平台既有的会话事件流。
 *
 * <p><b>为什么复用会话事件流而不新造一套留痕通道</b>：
 * 平台已有 {@link SessionEventStream} 承载「文本增量、工具调用起止、
 * 子智能体事件」，且每条事件都带运行标识、按运行隔离。
 * 多智能体能力若另立一套存储，就会重演
 * 「权限能力与 MCP 网关各有一套审计 SPI、互不相通」的老问题 ——
 * 留痕分散意味着排查时要先猜「哪条通道里有这次派发」。
 *
 * <p><b>留痕只表达「派了谁」</b>：子任务的内容与成败不在此处 ——
 * 内容由框架的工具结果承载，成败由框架的工具结果状态承载。
 * 本出口只保证「失败可定位到具体子智能体」这一条治理要求：
 * 出了子任务失败，能从事件流里查出是哪个子智能体被派发过。
 *
 * <p><b>零技术栈</b>：只用平台契约类型。
 */
public final class SessionEventSubAgentTraceSink implements SubAgentTraceSink {

    /** 会话事件流 —— 留痕的落点。 */
    private final SessionEventStream eventStream;

    /**
     * 构造留痕出口。
     *
     * @param eventStream 会话事件流；不可为 {@code null}
     * @throws IllegalArgumentException 事件流为 {@code null} 时抛出
     */
    public SessionEventSubAgentTraceSink(SessionEventStream eventStream) {
        if (eventStream == null) {
            throw new IllegalArgumentException("会话事件流不能为空");
        }
        this.eventStream = eventStream;
    }

    @Override
    public void record(String runId, String subAgentName) {
        if (runId == null || runId.isBlank()) {
            throw new IllegalArgumentException("运行标识不能为空");
        }
        if (subAgentName == null || subAgentName.isBlank()) {
            throw new IllegalArgumentException("子智能体标识不能为空");
        }
        eventStream.publish(SessionEvent.subagentEvent(runId, subAgentName));
    }
}
