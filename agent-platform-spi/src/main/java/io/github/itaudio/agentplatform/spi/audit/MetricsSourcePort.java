package io.github.itaudio.agentplatform.spi.audit;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;

/**
 * 指标采集端口 —— 第 17 层（弹性伸缩）的可插拔边界。
 *
 * <p><b>「采集」与「拉取历史」是两件事</b>：
 * 采集是<b>现在</b>发生了什么（当前值、瞬时状态），
 * 拉取历史是<b>过去</b>发生了什么（时间序列）。
 * 伸缩决策需要前者，事后复盘与告警阈值标定需要后者 ——
 * 只做采集的实现无法支撑「为什么在 3:15 扩容」这类追问。
 *
 * <p><b>降级实现给出的是「固定阈值策略」而不是「假指标」</b>：
 * 降级不是返回随机数或零，而是用<b>保守的、无外部依赖的</b>判定
 * 给出可解释的结论。返回零会让「当前无负载」与「采集失败」不可区分，
 * 而这两种情况的处置方式完全相反。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface MetricsSourcePort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "metrics.source";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现的标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 采集单个指标的当前值。
     *
     * @param metricName 指标名；不可为空白
     * @return 指标采样点；该指标不存在时返回空
     * @throws IllegalArgumentException 指标名为空白时抛出
     * @throws MetricsSourceException 采集失败时抛出（错误须可定位）
     */
    java.util.Optional<MetricSample> collect(String metricName);

    /**
     * 采集一组指标的当前值。
     *
     * @param metricNames 指标名列表；不可为 {@code null}
     * @return 采样点列表，按传入顺序排列；不存在的指标不出现在结果中
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws MetricsSourceException 采集失败时抛出（错误须可定位）
     */
    List<MetricSample> collectAll(List<String> metricNames);

    /**
     * 写入一个采样点。
     *
     * <p><b>为什么读端口上要有写入口</b>：
     * 降级实现的本质是「<b>被平台侧显式写入</b>的真实记录」——
     * 降级时外部监控不可用，平台自己就是数据源，
     * 写入什么就报什么，读不到就说「没有这个指标」。
     * 没有写入入口，降级实现只能永远是空的，那样的降级毫无价值。
     *
     * <p><b>为什么是默认方法而不是抽象方法</b>：
     * 拉取型实现（Prometheus、云监控）没有「写入」概念 ——
     * 它们的数据由被观测系统产生。
     * 做成 {@code default} 让纯拉取实现<b>无需实现即可满足契约</b>，
     * 而支持写入的实现覆盖它以获得「写入后必须能采集到」的一致性。
     *
     * <p><b>默认实现的行为</b>：拒绝写入。
     * 这是有意的 —— 「静默丢弃」会让调用方以为指标已生效，
     * 而拉取型实现上的一次写入本就无处可去。
     * 抛出的异常让调用方能立刻发现「这个实现不支持写入」。
     *
     * @param sample 采样点；不可为 {@code null}
     * @throws IllegalArgumentException 采样点为 {@code null} 时抛出
     * @throws MetricsSourceException 实现不支持写入时抛出（错误须可定位）
     */
    default void record(MetricSample sample) {
        if (sample == null) {
            throw new IllegalArgumentException("指标采样点不能为空");
        }
        throw new MetricsSourceException(
                "指标采集实现 " + id() + " 不支持写入：其数据由被观测系统产生");
    }

    /**
     * 拉取某指标的历史时间序列。
     *
     * @param metricName 指标名；不可为空白
     * @param from       起始时刻（含）；不可为 {@code null}
     * @param to         结束时刻（含）；不可为 {@code null}
     * @return 采样点列表，按时间升序；无数据时返回空列表
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws MetricsSourceException 拉取失败时抛出（错误须可定位）
     */
    List<MetricSample> history(String metricName, Instant from, Instant to);

    /**
     * 列出全部已知指标名。
     *
     * @return 指标名列表；不可为 {@code null}
     * @throws MetricsSourceException 读取失败时抛出（错误须可定位）
     */
    List<String> metricNames();

    /**
     * 指标采集端口的失败异常。
     *
     * <p><b>零技术栈</b>：本异常类型只携带字符串信息。
     */
    class MetricsSourceException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位
         */
        public MetricsSourceException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public MetricsSourceException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 指标采样点 —— 某指标在某一时刻的取值。
     *
     * @param metricName 指标名；不可为空白
     * @param value      指标取值
     * @param recordedAt 采样时刻；不可为 {@code null}
     * @param labels     维度标签；缺省时视为空映射
     */
    record MetricSample(String metricName, double value, Instant recordedAt,
            java.util.Map<String, String> labels) {

        /**
         * 规范化构造：校验指标名与采样时刻，并冻结标签映射。
         *
         * @throws IllegalArgumentException 指标名为空白或采样时刻为 {@code null} 时抛出
         */
        public MetricSample {
            if (metricName == null || metricName.isBlank()) {
                throw new IllegalArgumentException("指标名不能为空");
            }
            if (recordedAt == null) {
                throw new IllegalArgumentException("指标采样时刻不能为空");
            }
            metricName = metricName.trim();
            labels = labels == null ? java.util.Map.of() : java.util.Map.copyOf(labels);
        }
    }
}
