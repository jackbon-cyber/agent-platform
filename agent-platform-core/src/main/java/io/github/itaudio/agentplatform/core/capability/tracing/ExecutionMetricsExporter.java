package io.github.itaudio.agentplatform.core.capability.tracing;

import io.github.itaudio.agentplatform.spi.observability.ExecutionMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 执行度量的指标出口 —— 把 {@link ExecutionMetrics} 翻译成 Micrometer 指标。
 *
 * <p><b>为什么需要它</b>：{@link ExecutionMetrics} 只是一个不可变的度量快照，
 * 没有任何东西把它送到运维看得见的地方。没有出口，
 * 「有多少调用结果未知」这个问题只能靠人查数据库回答。
 *
 * <p><b>未知与超时绝不并入失败</b>：
 * 它们的处置完全不同（查证 vs 重试），因此各自独立成一条指标。
 * 看板上把三者混成「错误率」，运维就会对未知态做重试 ——
 * 那正是重复副作用的来源。
 *
 * <p><b>耗时用分布摘要而非平均值</b>：
 * 平均值会把「99% 是 20ms、1% 是 30s」显示成一个温和的数字。
 * 分位才能暴露长尾。
 *
 * <p><b>零业务依赖</b>：只依赖 Micrometer 的 {@link MeterRegistry}，
 * 不引入任何具体的导出器（Prometheus / OTLP 由部署侧选择）。
 */
public final class ExecutionMetricsExporter {

    /** 成功数指标名。 */
    public static final String METRIC_SUCCEEDED = "agent.platform.execution.succeeded";

    /** 可确认失败数指标名。 */
    public static final String METRIC_FAILED = "agent.platform.execution.failed";

    /** 结果未知数指标名。 */
    public static final String METRIC_UNKNOWN = "agent.platform.execution.unknown";

    /** 超时数指标名。 */
    public static final String METRIC_TIMED_OUT = "agent.platform.execution.timed_out";

    /** 重试次数指标名。 */
    public static final String METRIC_RETRIED = "agent.platform.execution.retried";

    /** 发件箱积压指标名。 */
    public static final String METRIC_OUTBOX_BACKLOG = "agent.platform.execution.outbox.backlog";

    /** 耗时分布指标名。 */
    public static final String METRIC_DURATION = "agent.platform.execution.duration";

    /** 指标注册表。 */
    private final MeterRegistry registry;

    /**
     * 各计数的当前值 —— 指标是累积快照，Gauge 要读最新值而不是构造时的值。
     *
     * <p>按指标名索引：同一个注册表可能被多个出口共享，
     * 用实例字段会让后建的出口覆盖前一个的读数。
     */
    private final Map<String, AtomicLong> currentValues = new ConcurrentHashMap<>();

    /**
     * 以指标注册表构造出口。
     *
     * @param registry 指标注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public ExecutionMetricsExporter(MeterRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("指标注册表不能为空");
        }
        this.registry = registry;
    }

    /**
     * 发布一份度量快照。
     *
     * <p><b>可重复调用</b>：每次都用最新快照覆盖读数，
     * 而不是累加 —— 快照本身就是累积量，再累加会把数字翻倍。
     *
     * @param metrics 度量快照；不可为 {@code null}
     * @throws IllegalArgumentException 快照为 {@code null} 时抛出
     */
    public void publish(ExecutionMetrics metrics) {
        if (metrics == null) {
            throw new IllegalArgumentException("度量快照不能为空");
        }
        setGauge(METRIC_SUCCEEDED, "有结论的成功调用数", metrics.succeeded());
        setGauge(METRIC_FAILED, "可确认失败的调用数", metrics.failed());
        setGauge(METRIC_UNKNOWN, "结果未知的调用数（必须查证，不得重试）", metrics.unknown());
        setGauge(METRIC_TIMED_OUT, "超时的调用数（外部动作可能已发生）", metrics.timedOut());
        setGauge(METRIC_RETRIED, "重试次数", metrics.retried());
        setGauge(METRIC_OUTBOX_BACKLOG, "发件箱积压（待发送事件数）", metrics.outboxBacklog());
        recordDurations(metrics.durations());
    }

    /**
     * 读取某条计数指标的当前值。
     *
     * @param metricName 指标名
     * @return 当前值；未发布过时为空
     */
    public java.util.Optional<Long> currentValue(String metricName) {
        AtomicLong value = currentValues.get(metricName);
        return value == null ? java.util.Optional.empty() : java.util.Optional.of(value.get());
    }

    /**
     * 设置一条计数指标。
     *
     * <p>Gauge 绑定到 {@link AtomicLong} 上：注册表随时读，读的都是最新值。
     *
     * @param name        指标名
     * @param description 说明
     * @param value       当前值
     */
    private void setGauge(String name, String description, long value) {
        AtomicLong holder = currentValues.computeIfAbsent(name, key -> {
            AtomicLong created = new AtomicLong();
            Gauge.builder(key, created, AtomicLong::get)
                    .description(description)
                    .register(registry);
            return created;
        });
        holder.set(value);
    }

    /**
     * 记录耗时样本。
     *
     * <p><b>每条样本都记</b>：只记平均值会丢掉长尾。
     *
     * @param durations 耗时样本
     */
    private void recordDurations(List<Duration> durations) {
        if (durations == null || durations.isEmpty()) {
            return;
        }
        io.micrometer.core.instrument.DistributionSummary summary =
                io.micrometer.core.instrument.DistributionSummary
                        .builder(METRIC_DURATION)
                        .description("工具调用的耗时分布")
                        .publishPercentiles(0.5, 0.95, 0.99)
                        .register(registry);
        for (Duration duration : durations) {
            if (duration != null && !duration.isNegative()) {
                summary.record(duration.toMillis());
            }
        }
    }

    /**
     * 记录一次被拒绝的调用。
     *
     * <p><b>拒绝单独成一条带原因的指标</b>：
     * 「被权限拒绝」与「调用失败」是两件事 ——
     * 前者说明策略在起作用，后者说明外部系统有问题。
     *
     * @param reason 拒绝原因（如 {@code permission_denied} / {@code approval_pending}）
     */
    public void recordRejection(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("拒绝原因不能为空");
        }
        Counter.builder("agent.platform.execution.rejected")
                .description("被平台拒绝的调用数")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }
}
