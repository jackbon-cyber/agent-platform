package io.github.itaudio.agentplatform.core.capability.tracing;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 运行指标记录器 —— 以 Micrometer 暴露运行指标。
 *
 * <p><b>为什么用 Micrometer</b>：规格要求「指标 SHALL 可被标准的指标采集系统抓取」。
 * Micrometer 是 Spring Boot 生态的指标门面，
 * 应用接入 Prometheus / Datadog 等后端时只需换 registry 实现，无需改埋点代码。
 *
 * <p><b>指标清单</b>（对应可观测性规格「运行指标」）：
 * <ul>
 *   <li>{@code agent.platform.runs} —— 运行次数，维度：智能体、结果状态；</li>
 *   <li>{@code agent.platform.duration} —— 运行时延分布，维度：智能体；</li>
 *   <li>{@code agent.platform.tokens} —— token 消耗，维度：智能体、类型；</li>
 *   <li>{@code agent.platform.tool.calls} —— 工具调用次数，维度：工具、结果状态；</li>
 *   <li>{@code agent.platform.queue.depth} —— 等待队列深度（瞬时值）。</li>
 * </ul>
 *
 * <p><b>维度标签</b>：全部指标都带智能体维度，
 * 使聚合分析可以按智能体切分；结果状态维度区分成功与失败。
 */
public final class MetricsRecorder {

    /** 运行次数指标名。 */
    public static final String METRIC_RUNS = "agent.platform.runs";

    /** 运行时延指标名。 */
    public static final String METRIC_DURATION = "agent.platform.duration";

    /** token 消耗指标名。 */
    public static final String METRIC_TOKENS = "agent.platform.tokens";

    /** 工具调用次数指标名。 */
    public static final String METRIC_TOOL_CALLS = "agent.platform.tool.calls";

    /** 等待队列深度指标名。 */
    public static final String METRIC_QUEUE_DEPTH = "agent.platform.queue.depth";

    /** 指标注册表。 */
    private final MeterRegistry registry;

    /** 等待队列深度的瞬时值。 */
    private final AtomicInteger queueDepth = new AtomicInteger(0);

    /**
     * 以给定的指标注册表创建。
     *
     * @param registry 指标注册表
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public MetricsRecorder(MeterRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("指标注册表不能为空");
        }
        this.registry = registry;
        Gauge.builder(METRIC_QUEUE_DEPTH, queueDepth, AtomicInteger::get)
                .description("等待队列深度")
                .register(registry);
    }

    /**
     * 记录一次运行。
     *
     * @param agentId 智能体标识
     * @param status  结果状态（如 {@code success} / {@code failure}）
     * @param latency 运行时延
     * @throws IllegalArgumentException 参数为空时抛出
     */
    public void recordRun(String agentId, String status, Duration latency) {
        requireAgent(agentId);
        requireStatus(status);
        Counter.builder(METRIC_RUNS)
                .tag("agent", agentId)
                .tag("status", status)
                .register(registry)
                .increment();
        if (latency != null && !latency.isNegative()) {
            Timer.builder(METRIC_DURATION)
                    .tag("agent", agentId)
                    .register(registry)
                    .record(latency);
        }
    }

    /**
     * 记录 token 消耗。
     *
     * @param agentId 智能体标识
     * @param type    token 类型（如 {@code input} / {@code output} /
     *                {@code cache_read} / {@code cache_write}）
     * @param amount 消耗量
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public void recordTokens(String agentId, String type, long amount) {
        requireAgent(agentId);
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("token 类型不能为空");
        }
        if (amount < 0) {
            throw new IllegalArgumentException("token 消耗量不能为负数");
        }
        Counter.builder(METRIC_TOKENS)
                .tag("agent", agentId)
                .tag("type", type)
                .register(registry)
                .increment(amount);
    }

    /**
     * 记录一次工具调用。
     *
     * @param toolName 工具名
     * @param status   结果状态（如 {@code success} / {@code failure}）
     * @throws IllegalArgumentException 参数为空时抛出
     */
    public void recordToolCall(String toolName, String status) {
        if (toolName == null || toolName.isBlank()) {
            throw new IllegalArgumentException("工具名不能为空");
        }
        requireStatus(status);
        Counter.builder(METRIC_TOOL_CALLS)
                .tag("tool", toolName)
                .tag("status", status)
                .register(registry)
                .increment();
    }

    /**
     * 记录等待队列深度。
     *
     * @param depth 队列深度；不可为负
     * @throws IllegalArgumentException 深度为负时抛出
     */
    public void recordQueueDepth(int depth) {
        if (depth < 0) {
            throw new IllegalArgumentException("队列深度不能为负数");
        }
        queueDepth.set(depth);
    }

    /**
     * 校验智能体标识。
     *
     * @param agentId 智能体标识
     */
    private static void requireAgent(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("智能体标识不能为空");
        }
    }

    /**
     * 校验结果状态。
     *
     * @param status 结果状态
     */
    private static void requireStatus(String status) {
        if (status == null || status.isBlank()) {
            throw new IllegalArgumentException("结果状态不能为空");
        }
    }
}
