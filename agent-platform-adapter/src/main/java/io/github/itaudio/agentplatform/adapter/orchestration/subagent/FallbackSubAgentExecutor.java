package io.github.itaudio.agentplatform.adapter.orchestration.subagent;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 兜底子智能体执行器 —— 第 5 层的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「测试替身」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 真实子智能体执行环境不可用时（离线演示、远程委派故障），
 * 编排链路仍然跑得通，返回一个<b>确定的</b>结果而不是把异常抛给业务方。
 *
 * <p><b>为什么降级实现仍要返回任务句柄</b>：
 * 调用方要靠任务标识追踪与取消 ——
 * 不返回标识就等于让调用方对已派发任务失去任何控制力。
 *
 * <p><b>为什么降级实现不支持取消</b>：
 * 它不真的执行任何东西，没有可取消的运行中任务 ——
 * 谎称支持取消会让调用方以为长任务已经停下。
 * 该事实由 {@link #capability()} 如实声明。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FallbackSubAgentExecutor implements SubAgentExecutorPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_SUBAGENT_FALLBACK;

    /** 端口标识。 */
    public static final String PORT_ID = SubAgentExecutorPort.PORT_ID;

    /** 默认输出文本 —— 降级执行的确定性结果。 */
    public static final String DEFAULT_OUTPUT = "子智能体执行环境不可用，已返回降级结果";

    /** 派发标识序号 —— 保证标识唯一。 */
    private final AtomicLong taskSequence = new AtomicLong();

    /** 已派发任务的标识集合 —— 供结果回收时校验。 */
    private final Map<String, String> dispatchedTasks = new ConcurrentHashMap<>();

    /** 输出文本。 */
    private final String output;

    /**
     * 以默认输出文本创建。
     */
    public FallbackSubAgentExecutor() {
        this(DEFAULT_OUTPUT);
    }

    /**
     * 以指定输出文本创建。
     *
     * @param output 输出文本；不可为空白
     * @throws IllegalArgumentException 输出文本为空白时抛出
     */
    public FallbackSubAgentExecutor(String output) {
        if (output == null || output.isBlank()) {
            throw new IllegalArgumentException("降级执行输出文本不能为空");
        }
        this.output = output;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public SubAgentTaskHandle dispatch(SubAgentExecutionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("子智能体执行请求不能为空");
        }
        String taskId = "subagent-fallback-" + taskSequence.incrementAndGet();
        dispatchedTasks.put(taskId, request.subAgentName());
        return new SubAgentTaskHandle(taskId, request.subAgentName());
    }

    @Override
    public SubAgentExecutionResult awaitResult(String taskId, Duration timeout) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体任务标识不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("子智能体结果等待超时不能为空");
        }
        String normalizedId = taskId.trim();
        String subAgentName = dispatchedTasks.remove(normalizedId);
        if (subAgentName == null) {
            throw new io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort
                    .SubAgentExecutionException(
                    "子智能体任务 " + normalizedId + " 不存在 —— 可能从未派发或已被回收");
        }
        return SubAgentExecutionResult.completed(normalizedId, output);
    }

    @Override
    public boolean cancel(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体任务标识不能为空");
        }
        // 降级实现没有运行中的任务 ——
        // 取消一个不存在的任务被视为「已经达成目标」，不抛异常。
        return false;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_CANCELLATION, "false",
                SUPPORTS_REMOTE_DELEGATION, "false"));
    }
}
