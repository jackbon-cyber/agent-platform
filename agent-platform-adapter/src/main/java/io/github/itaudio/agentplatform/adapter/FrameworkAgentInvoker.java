package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import java.time.Duration;

/**
 * 框架调用实现 —— 把框架智能体的调用结果翻译成平台侧的文本结果。
 *
 * <p><b>框架类型不出本类的公开签名</b>：实现 {@link AgentInvoker} 端口，
 * 而该端口只含平台类型（{@link AgentHandle} / 字符串 / {@link InvocationResult}）。
 * {@link HarnessAgent} / {@link RuntimeContext} / {@link Msg} 只出现在
 * 私有字段与私有方法上 —— 边界守护测试逐类扫描这条约束。
 *
 * <p><b>为什么用带 {@link RuntimeContext} 的 {@code call} 重载</b>：
 * 框架的 {@code CallableAgent} 接口上所有 {@code call} 重载都<b>没有</b>
 * {@code RuntimeContext}，只有 {@code ReActAgent} 自己有。
 * {@code RuntimeContext} 承载会话标识与智能体状态 ——
 * 它是「会话间状态不串」这条契约的落点。
 * 若改用不带上下文的重载，框架会落到默认状态，
 * 不同会话的短时记忆将互相可见。
 *
 * <p><b>为什么空响应算失败</b>：「调用成功但没有输出」是最容易伪装成正常的一种坏结果 ——
 * 调用方会以为智能体答了「不知道」。按平台对「不得静默成功」的要求，
 * 空输出必须显式失败。
 */
public final class FrameworkAgentInvoker implements AgentInvoker {

    /** 默认调用超时。 */
    public static final Duration DEFAULT_CALL_TIMEOUT = Duration.ofSeconds(60);

    /** 调用超时；不可为 {@code null}。 */
    private final Duration callTimeout;

    /**
     * 以默认超时构造。
     */
    public FrameworkAgentInvoker() {
        this(DEFAULT_CALL_TIMEOUT);
    }

    /**
     * 以给定超时构造。
     *
     * @param callTimeout 调用超时；不可为 {@code null}
     * @throws IllegalArgumentException 超时为 {@code null} 时抛出
     */
    public FrameworkAgentInvoker(Duration callTimeout) {
        if (callTimeout == null) {
            throw new IllegalArgumentException("调用超时不能为空");
        }
        this.callTimeout = callTimeout;
    }

    @Override
    public InvocationResult invoke(AgentHandle agent, String sessionId, String input) {
        if (agent == null) {
            return InvocationResult.failure("调用失败于参数校验：未指定被调用的智能体");
        }
        if (input == null || input.isBlank()) {
            return InvocationResult.failure("调用失败于参数校验：输入不能为空");
        }

        HarnessAgent frameworkAgent = resolveFrameworkAgent(agent);
        if (frameworkAgent == null) {
            return InvocationResult.failure(
                    "调用失败于装配阶段：智能体尚未完成装配，无法驱动其执行");
        }

        try {
            Msg response = frameworkAgent.getDelegate()
                    .call(input, runtimeContextFor(frameworkAgent, sessionId))
                    .block(callTimeout);
            return extractResult(response);
        } catch (RuntimeException failure) {
            if (isTimeout(failure)) {
                return InvocationResult.failure(
                        "调用失败于执行阶段：智能体调用超时（超过 " + callTimeout.toSeconds() + " 秒）");
            }
            // Reactor 的 block() 在非阻塞线程上也会抛 IllegalStateException —— 属执行阶段的问题。
            return InvocationResult.failure(
                    "调用失败于执行阶段：智能体调用未能完成（" + describe(failure) + "）");
        }
    }

    /**
     * 判断异常是否为超时所致。
     *
     * <p><b>为什么按消息判定</b>：Reactor 的 {@code block(Duration)} 超时
     * <b>不抛受检异常</b>，而是以 {@link IllegalStateException} 呈现，
     * 其消息含 {@code Timeout} 字样 —— 没有可用的超时专用异常类型。
     *
     * @param failure 异常
     * @return 是否为超时
     */
    private boolean isTimeout(RuntimeException failure) {
        String message = failure.getMessage();
        return message != null && message.contains("Timeout");
    }

    /**
     * 解析句柄对应的框架智能体。
     *
     * <p>反查走 {@link FrameworkAgentHandle} 的<b>包级可见字段</b> ——
     * 框架类型不越过边界，且句柄的方法签名保持无框架类型。
     *
     * @param agent 平台侧句柄
     * @return 框架智能体；无法解析时为 {@code null}
     */
    private HarnessAgent resolveFrameworkAgent(AgentHandle agent) {
        if (agent instanceof FrameworkAgentHandle frameworkHandle) {
            return frameworkHandle.agent;
        }
        return null;
    }

    /**
     * 构造承载会话标识与状态的运行上下文。
     *
     * @param frameworkAgent 框架智能体
     * @param sessionId      会话标识；可为空
     * @return 运行上下文
     */
    private RuntimeContext runtimeContextFor(HarnessAgent frameworkAgent, String sessionId) {
        AgentState state = resolveSessionState(frameworkAgent, sessionId);
        RuntimeContext.Builder builder = RuntimeContext.builder();
        if (sessionId != null && !sessionId.isBlank()) {
            builder.sessionId(sessionId);
        }
        if (state != null) {
            builder.agentState(state);
        }
        return builder.build();
    }

    /**
     * 解析会话对应的智能体状态。
     *
     * <p>框架按 {@code (userId, sessionId)} 槽位隔离状态 ——
     * 不同会话的短时记忆互不可见，这正是「会话隔离」的落点。
     * 会话标识缺失时回退到框架默认状态。
     *
     * @param frameworkAgent 框架智能体
     * @param sessionId      会话标识；可为空
     * @return 会话状态；不可用时为 {@code null}
     */
    private AgentState resolveSessionState(HarnessAgent frameworkAgent, String sessionId) {
        if (sessionId == null
                || sessionId.isBlank()
                || FrameworkShortTermMemoryPort.DEFAULT_SESSION_ID.equals(sessionId)) {
            return frameworkAgent.getAgentState();
        }
        return frameworkAgent.getDelegate().getAgentState(null, sessionId);
    }

    /**
     * 从框架响应中提取平台侧的文本结果。
     *
     * @param response 框架响应；可为 {@code null}
     * @return 调用结果
     */
    private InvocationResult extractResult(Msg response) {
        if (response == null) {
            return InvocationResult.failure(
                    "调用失败于响应提取阶段：智能体未返回任何响应");
        }
        String text = response.getTextContent();
        if (text == null || text.isBlank()) {
            return InvocationResult.failure(
                    "调用失败于响应提取阶段：智能体未产出文本响应");
        }
        return InvocationResult.success(text);
    }

    /**
     * 描述异常 —— 取可定位信息，但<b>不含堆栈</b>。
     *
     * @param failure 异常
     * @return 可定位的描述
     */
    private String describe(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        return failure.getClass().getSimpleName() + ": " + message;
    }
}
