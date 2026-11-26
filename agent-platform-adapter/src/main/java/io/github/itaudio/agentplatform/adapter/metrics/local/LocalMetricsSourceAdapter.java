package io.github.itaudio.agentplatform.adapter.metrics.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 本地指标采集适配器 —— 指标采集端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * Prometheus 或云监控不可用时平台 SHALL 使用降级实现而非直接失败。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>「固定阈值策略」而不是「假指标」</b>：
 * 降级实现不给出一个编造的数值 ——
 * 那样「当前负载为 0」与「采集失败」将无法区分，
 * 而这两种情况的处置方式完全相反。
 * 本实现提供的是<b>真实记录</b>：由平台侧显式写入的采样点，
 * 写入什么就报什么，读不到就说「没有这个指标」。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class LocalMetricsSourceAdapter implements MetricsSourcePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.METRICS_SOURCE_LOCAL;

    /** 端口标识。 */
    public static final String PORT_ID = MetricsSourcePort.PORT_ID;

    /** 指标名 → 该指标的历史采样点，保持写入顺序。 */
    private final ConcurrentMap<String, List<MetricSample>> samplesByMetric =
            new ConcurrentHashMap<>();

    /**
     * 构造本地指标采集适配器。
     */
    public LocalMetricsSourceAdapter() {
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "true"));
    }

    @Override
    public java.util.Optional<MetricSample> collect(String metricName) {
        if (metricName == null || metricName.isBlank()) {
            throw new IllegalArgumentException("指标名不能为空");
        }
        List<MetricSample> samples = samplesByMetric.get(metricName.trim());
        if (samples == null || samples.isEmpty()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(samples.get(samples.size() - 1));
    }

    @Override
    public List<MetricSample> collectAll(List<String> metricNames) {
        if (metricNames == null) {
            throw new IllegalArgumentException("指标名列表不能为空");
        }
        List<MetricSample> collected = new ArrayList<>();
        for (String metricName : metricNames) {
            collect(metricName).ifPresent(collected::add);
        }
        return List.copyOf(collected);
    }

    @Override
    public List<MetricSample> history(String metricName, Instant from, Instant to) {
        if (metricName == null || metricName.isBlank()) {
            throw new IllegalArgumentException("指标名不能为空");
        }
        if (from == null) {
            throw new IllegalArgumentException("起始时刻不能为空");
        }
        if (to == null) {
            throw new IllegalArgumentException("结束时刻不能为空");
        }
        List<MetricSample> samples = samplesByMetric.get(metricName.trim());
        if (samples == null) {
            return List.of();
        }
        List<MetricSample> matched = new ArrayList<>();
        synchronized (samples) {
            for (MetricSample sample : samples) {
                if (sample.recordedAt().isBefore(from) || sample.recordedAt().isAfter(to)) {
                    continue;
                }
                matched.add(sample);
            }
        }
        matched.sort(Comparator.comparing(MetricSample::recordedAt));
        return List.copyOf(matched);
    }

    @Override
    public List<String> metricNames() {
        return List.copyOf(samplesByMetric.keySet());
    }

    /**
     * 写入一个采样点。
     *
     * <p><b>为什么降级实现需要写入入口</b>：
     * 降级不等于「什么都不做」——
     * 它意味着「不依赖外部监控系统，但平台自身仍然记录」。
     * 没有写入入口，降级实现只能永远是空的，
     * 那样的降级毫无价值。
     *
     * @param sample 采样点；不可为 {@code null}
     */
    @Override
    public void record(MetricSample sample) {
        if (sample == null) {
            throw new IllegalArgumentException("指标采样点不能为空");
        }
        List<MetricSample> samples = samplesByMetric
                .computeIfAbsent(sample.metricName(), ignored -> new ArrayList<>());
        synchronized (samples) {
            samples.add(sample);
        }
    }

    /**
     * 写入一个采样点（便捷重载）。
     *
     * @param metricName 指标名；不可为空白
     * @param value      指标取值
     */
    public void record(String metricName, double value) {
        record(new MetricSample(metricName, value, Instant.now(), Map.of()));
    }
}
