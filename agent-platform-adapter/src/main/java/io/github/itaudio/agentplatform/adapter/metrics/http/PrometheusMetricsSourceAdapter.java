package io.github.itaudio.agentplatform.adapter.metrics.http;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Prometheus 指标采集适配器 —— 指标采集端口的<b>生产实现</b>。
 *
 * <p><b>为什么走 Prometheus 的 HTTP 暴露格式而不是厂商 SDK</b>：
 * Prometheus 的 {@code /metrics} 端点是<b>事实标准</b> ——
 * 云监控、各类采集器都兼容这个格式。
 * 走这个格式意味着「换监控后端只换一个基址」，
 * 契约与调用方都不变，且不引入任何厂商类型。
 *
 * <p><b>协议形态</b>：
 * {@code GET {基址}/metrics} 返回 Prometheus 文本曝光格式：
 * <pre>{@code
 * # HELP agent_requests_total 请求总数
 * # TYPE agent_requests_total counter
 * agent_requests_total{method="GET"} 42
 * }</pre>
 *
 * <p><b>「历史」在本实现中是「按时间窗口的重采样」</b>：
 * Prometheus 的查询接口（{@code /api/v1/query_range}）与文本曝光格式是两条路。
 * 本实现走<b>文本曝光格式 + 本地采样</b>：
 * 采集端定时抓取并保留本地窗口，
 * 查询历史时从本地窗口返回 ——
 * 这让实现只依赖一个端点，且历史查询不依赖服务端支持
 * PrometheusQL 范围查询。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class PrometheusMetricsSourceAdapter implements MetricsSourcePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.METRICS_SOURCE_PROMETHEUS;

    /** 端口标识。 */
    public static final String PORT_ID = MetricsSourcePort.PORT_ID;

    /** 默认请求超时。 */
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(5);

    /** 默认历史窗口容量 —— 保留最近多少个采样点。 */
    public static final int DEFAULT_WINDOW_CAPACITY = 512;

    /** 采样端点基址。 */
    private final URI baseUri;

    /** 单次请求超时。 */
    private final Duration requestTimeout;

    /** HTTP 客户端。 */
    private final HttpClient httpClient;

    /** 历史窗口容量。 */
    private final int windowCapacity;

    /** 指标名 → 该指标的历史采样点，保持写入顺序。 */
    private final Map<String, List<MetricSample>> samplesByMetric = new LinkedHashMap<>();

    /**
     * 以基址构造。
     *
     * @param baseUri 采集端点基址；不可为 {@code null}
     */
    public PrometheusMetricsSourceAdapter(String baseUri) {
        this(baseUri, DEFAULT_REQUEST_TIMEOUT, DEFAULT_WINDOW_CAPACITY);
    }

    /**
     * 以基址、超时与窗口容量构造。
     *
     * @param baseUri        采集端点基址；不可为 {@code null}
     * @param requestTimeout 单次请求超时；不可为 {@code null}
     * @param windowCapacity 历史窗口容量；必须为正数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public PrometheusMetricsSourceAdapter(
            String baseUri, Duration requestTimeout, int windowCapacity) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("采集端点基址不能为空");
        }
        if (requestTimeout == null) {
            throw new IllegalArgumentException("请求超时不能为空");
        }
        if (windowCapacity <= 0) {
            throw new IllegalArgumentException("历史窗口容量必须为正数: " + windowCapacity);
        }
        this.baseUri = URI.create(baseUri.trim());
        this.requestTimeout = requestTimeout;
        this.windowCapacity = windowCapacity;
        // 指标端点是被观测系统自身暴露的内网/回环地址，必须直连：
        // 若 JVM 被注入 http.proxyHost（CI、开发机代理工具、其他测试的系统属性），
        // 回环抓取会误走代理并超时——与 AgentOS IntegrationHubService 的直连修复同理。
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(requestTimeout)
                .proxy(ProxySelector.of(null))
                .build();
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(DEGRADED, "false"));
    }

    @Override
    public java.util.Optional<MetricSample> collect(String metricName) {
        if (metricName == null || metricName.isBlank()) {
            throw new IllegalArgumentException("指标名不能为空");
        }
        Map<String, MetricSample> current = scrape();
        return java.util.Optional.ofNullable(current.get(metricName.trim()));
    }

    @Override
    public List<MetricSample> collectAll(List<String> metricNames) {
        if (metricNames == null) {
            throw new IllegalArgumentException("指标名列表不能为空");
        }
        Map<String, MetricSample> current = scrape();
        List<MetricSample> collected = new ArrayList<>();
        for (String metricName : metricNames) {
            MetricSample sample = current.get(metricName.trim());
            if (sample != null) {
                collected.add(sample);
            }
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
        for (MetricSample sample : samples) {
            if (sample.recordedAt().isBefore(from) || sample.recordedAt().isAfter(to)) {
                continue;
            }
            matched.add(sample);
        }
        // 必须按采样时刻排序 ——
        // 本地窗口的写入顺序是「谁先被记录」，
        // 而历史查询的契约是「按时间升序」——
        // 两者在乱序写入时并不相同。
        matched.sort(Comparator.comparing(MetricSample::recordedAt));
        return List.copyOf(matched);
    }

    @Override
    public List<String> metricNames() {
        return List.copyOf(samplesByMetric.keySet());
    }

    /**
     * 抓取一次指标并记入本地历史窗口。
     *
     * <p><b>抓取与记录必须同时发生</b>：
     * 若只抓取不记录，「历史」永远是空的；
     * 若只记录不抓取，就成了与外部监控脱钩的本地缓存。
     *
     * @return 本次抓取到的全部指标
     */
    private Map<String, MetricSample> scrape() {
        HttpRequest request = HttpRequest.newBuilder(resolve("/metrics"))
                .timeout(requestTimeout)
                .header("Accept", "text/plain")
                .GET()
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException exception) {
            throw new MetricsSourceException(
                    "指标采集适配器 " + id() + " 抓取指标失败: " + exception.getMessage(), exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new MetricsSourceException(
                    "指标采集适配器 " + id() + " 抓取指标被中断", exception);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new MetricsSourceException(
                    "指标采集适配器 " + id() + " 抓取指标失败: 服务端返回状态码 "
                            + response.statusCode());
        }
        Map<String, MetricSample> parsed = parseExposition(response.body());
        Instant now = Instant.now();
        for (Map.Entry<String, MetricSample> entry : parsed.entrySet()) {
            record(new MetricSample(
                    entry.getKey(), entry.getValue().value(), now, entry.getValue().labels()));
        }
        return parsed;
    }

    /**
     * 把一个采样点记入本地历史窗口。
     *
     * <p><b>为什么覆盖端口的默认写入实现</b>：
     * 端口的默认写入行为是「拒绝」——
     * 因为拉取型实现的数据由被观测系统产生。
     * 而本实现是<b>拉取 + 本地留存</b>的混合体：
     * 它从远端抓取，同时把抓到的历史留在本地窗口里。
     * 因此覆盖写入入口，把抓取结果落进本地窗口 ——
     * 这正是「历史查询不依赖服务端支持范围查询」的实现基础。
     *
     * @param sample 采样点
     */
    @Override
    public void record(MetricSample sample) {
        if (sample == null) {
            throw new IllegalArgumentException("指标采样点不能为空");
        }
        List<MetricSample> samples = samplesByMetric.computeIfAbsent(
                sample.metricName(), ignored -> new ArrayList<>());
        samples.add(sample);
        // 窗口是<b>有界</b>的 —— 无界窗口会随运行时间线性增长直到把堆吃满。
        while (samples.size() > windowCapacity) {
            samples.remove(0);
        }
    }

    /**
     * 把相对路径解析为绝对地址。
     *
     * @param path 相对路径
     * @return 绝对地址
     */
    private URI resolve(String path) {
        String base = baseUri.toString();
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return URI.create(trimmed + path);
    }

    /**
     * 解析 Prometheus 文本曝光格式。
     *
     * <p><b>为什么按「指标名 + 标签集合」聚合</b>：
     * 曝光格式里同一个指标名会出现多次（每次一组标签）。
     * 若逐行当作独立指标，{@code collect("name")} 会返回不确定的那一条；
     * 聚合后才能回答「这个指标现在是多少」。
     *
     * @param body 曝光格式文本
     * @return 指标名 → 采样点
     */
    static Map<String, MetricSample> parseExposition(String body) {
        Map<String, MetricSample> samples = new LinkedHashMap<>();
        Instant now = Instant.now();
        for (String line : body.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int spaceIndex = trimmed.lastIndexOf(' ');
            if (spaceIndex <= 0) {
                continue;
            }
            String series = trimmed.substring(0, spaceIndex);
            String valueText = trimmed.substring(spaceIndex + 1);
            double value;
            try {
                value = Double.parseDouble(valueText);
            } catch (NumberFormatException exception) {
                continue;
            }
            int braceIndex = series.indexOf('{');
            String metricName = braceIndex < 0 ? series : series.substring(0, braceIndex);
            if (metricName.isEmpty()) {
                continue;
            }
            Map<String, String> labels = new LinkedHashMap<>();
            if (braceIndex >= 0) {
                int braceEnd = series.lastIndexOf('}');
                if (braceEnd > braceIndex) {
                    parseLabels(series.substring(braceIndex + 1, braceEnd), labels);
                }
            }
            samples.put(metricName, new MetricSample(metricName, value, now, labels));
        }
        return samples;
    }

    /**
     * 解析标签串。
     *
     * @param text   标签串，形如 {@code method="GET",code="200"}
     * @param labels 标签目标映射
     */
    private static void parseLabels(String text, Map<String, String> labels) {
        for (String pair : text.split(",")) {
            int equalsIndex = pair.indexOf('=');
            if (equalsIndex <= 0) {
                continue;
            }
            String name = pair.substring(0, equalsIndex).trim();
            String value = pair.substring(equalsIndex + 1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            if (!name.isEmpty()) {
                labels.put(name, value);
            }
        }
    }
}
