package io.github.itaudio.agentplatform.core.capability.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.observability.ExecutionMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 执行度量出口的守卫。
 *
 * <p>守的是：未知与超时不得并入失败；无样本时不伪造数字；重复发布不翻倍。
 */
class ExecutionMetricsExporterTest {

    @Test
    @DisplayName("未知与超时各自独立成指标，绝不并入失败")
    void unknownAndTimedOutStaySeparateFromFailed() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExecutionMetricsExporter exporter = new ExecutionMetricsExporter(registry);

        exporter.publish(new ExecutionMetrics(
                10, 3, 7, 5, 2, 4, List.of(Duration.ofMillis(20))));

        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_SUCCEEDED))
                .contains(10L);
        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_FAILED))
                .as("失败只应是可确认失败，不得含未知与超时")
                .contains(3L);
        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_UNKNOWN))
                .contains(7L);
        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_TIMED_OUT))
                .contains(5L);
        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_OUTBOX_BACKLOG))
                .contains(4L);
    }

    @Test
    @DisplayName("重复发布是最新值覆盖，不是累加")
    void publishIsReplacementNotAccumulation() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExecutionMetricsExporter exporter = new ExecutionMetricsExporter(registry);

        exporter.publish(new ExecutionMetrics(10, 0, 0, 0, 0, 0, List.of()));
        exporter.publish(new ExecutionMetrics(10, 0, 0, 0, 0, 0, List.of()));

        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_SUCCEEDED))
                .as("快照本身是累积量，再累加会把数字翻倍")
                .contains(10L);
    }

    @Test
    @DisplayName("未发布过的指标没有值，而不是零")
    void unpublishedMetricIsEmpty() {
        ExecutionMetricsExporter exporter =
                new ExecutionMetricsExporter(new SimpleMeterRegistry());

        assertThat(exporter.currentValue(ExecutionMetricsExporter.METRIC_FAILED))
                .as("「没有数据」与「值为零」必须能区分")
                .isEmpty();
    }

    @Test
    @DisplayName("无耗时样本时不注册分布摘要")
    void noDurationSamplesRegistersNothing() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExecutionMetricsExporter exporter = new ExecutionMetricsExporter(registry);

        exporter.publish(ExecutionMetrics.empty());

        assertThat(registry.find(ExecutionMetricsExporter.METRIC_DURATION).summary())
                .as("没有样本却注册摘要，会让看板显示一条永久的零线")
                .isNull();
    }

    @Test
    @DisplayName("有耗时样本时注册分布摘要并记录全部样本")
    void durationSamplesAreRecorded() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExecutionMetricsExporter exporter = new ExecutionMetricsExporter(registry);

        exporter.publish(new ExecutionMetrics(0, 0, 0, 0, 0, 0, List.of(
                Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofSeconds(30))));

        assertThat(registry.find(ExecutionMetricsExporter.METRIC_DURATION).summary())
                .isNotNull();
        assertThat(registry.find(ExecutionMetricsExporter.METRIC_DURATION)
                .summary().count()).isEqualTo(3);
    }

    @Test
    @DisplayName("拒绝按原因分别计数")
    void rejectionsAreCountedByReason() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExecutionMetricsExporter exporter = new ExecutionMetricsExporter(registry);

        exporter.recordRejection("permission_denied");
        exporter.recordRejection("permission_denied");
        exporter.recordRejection("approval_pending");

        assertThat(registry.get("agent.platform.execution.rejected")
                .tag("reason", "permission_denied").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("agent.platform.execution.rejected")
                .tag("reason", "approval_pending").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("参数校验")
    void rejectsInvalidArguments() {
        assertThatThrownBy(() -> new ExecutionMetricsExporter(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("指标注册表");
        ExecutionMetricsExporter exporter =
                new ExecutionMetricsExporter(new SimpleMeterRegistry());
        assertThatThrownBy(() -> exporter.publish(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("度量快照");
        assertThatThrownBy(() -> exporter.recordRejection(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("拒绝原因");
    }
}
