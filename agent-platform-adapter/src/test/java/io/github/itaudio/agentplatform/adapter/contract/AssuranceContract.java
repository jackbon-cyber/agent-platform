package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.audit.AuditSinkPort;
import io.github.itaudio.agentplatform.spi.audit.MetricsSourcePort;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

/**
 * 保障层端口（评估 / 审计 / 指标）的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：
 * 它把「一个保障层实现必须满足什么」写成一组静态断言方法，
 * 由参数化运行器逐个喂进各实现执行。
 *
 * <p><b>为什么三个端口共用一个套件文件</b>：
 * 三个端口的断言量都不大，而拆成三个文件会让「套件」这个概念显得沉重。
 * 它们共享的核心主张是同一句话 ——
 * <b>「不可篡改、不可沉默、有据可查」</b>。
 */
public final class AssuranceContract {

    /** 契约断言使用的审计主体标识。 */
    public static final String ACTOR = "contract-actor";

    /** 契约断言使用的审计目标标识。 */
    public static final String TARGET = "contract-target";

    /** 契约断言使用的样本标识。 */
    public static final String SAMPLE_ID = "contract-sample";

    /** 契约断言使用的样本输入。 */
    public static final String INPUT = "contract-input";

    /** 契约断言使用的期望结果。 */
    public static final String EXPECTED = "contract-expected";

    /**
     * 契约断言使用的指标名。
     *
     * <p><b>为什么用下划线而不是点号</b>：
     * Prometheus 的指标名规范只允许下划线 ——
     * 用点号会让拉取型实现在「本地写入的样本」与
     * 「远端曝光的指标」之间对不上名字，
     * 同一组断言在两类实现上的含义就会分叉。
     * 选一个两边都合法的名字，断言才真正在断言同一件事。
     */
    public static final String METRIC_NAME = "contract_metric";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private AssuranceContract() {
    }

    // ==================== 审计落地 ====================

    /**
     * 执行全部审计落地契约断言。
     *
     * @param sinkFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verifyAuditSink(Supplier<AuditSinkPort> sinkFactory) {
        assertThat(sinkFactory).as("实现工厂不能为空").isNotNull();
        appendedEventCanBeSearched(sinkFactory);
        searchIsOrderedByTime(sinkFactory);
        archiveMovesRatherThanDeletes(sinkFactory);
        archivedEventsRemainSearchable(sinkFactory);
        countReflectsActiveEvents(sinkFactory);
        blankSearchArgumentsDoNotFilterEverything(sinkFactory);
        auditDegradationStateIsDeclared(sinkFactory);
    }

    /**
     * 追加的事件必须能被检索到。
     *
     * @param sinkFactory 实现工厂
     */
    public static void appendedEventCanBeSearched(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        sink.append(event(ACTOR, AuditAction.CONFIG_CHANGED, TARGET, Instant.now()));

        List<AuditEvent> found = sink.search(ACTOR, TARGET, AuditAction.CONFIG_CHANGED, null, null);

        assertThat(found)
                .as("追加的审计事件必须能被检索到")
                .hasSize(1);
        assertThat(found.get(0).actor()).isEqualTo(ACTOR);
        assertThat(found.get(0).target()).isEqualTo(TARGET);
        assertThat(found.get(0).action()).isEqualTo(AuditAction.CONFIG_CHANGED);
    }

    /**
     * 检索结果必须按时间升序。
     *
     * @param sinkFactory 实现工厂
     */
    public static void searchIsOrderedByTime(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, "target-c", base.plusSeconds(20)));
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, "target-a", base));
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, "target-b", base.plusSeconds(10)));

        List<AuditEvent> found = sink.search(ACTOR, null, null, null, null);

        assertThat(found)
                .as("检索结果必须按时间升序 —— 时间有序是审计检索的硬要求")
                .extracting(AuditEvent::target)
                .containsExactly("target-a", "target-b", "target-c");
    }

    /**
     * 归档是「移动」而不是「删除」。
     *
     * @param sinkFactory 实现工厂
     */
    public static void archiveMovesRatherThanDeletes(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, TARGET, base));
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, "target-new",
                base.plusSeconds(3600)));

        int archived = sink.archiveBefore(base.plusSeconds(1800));

        assertThat(archived)
                .as("归档必须返回本次归档的事件数")
                .isEqualTo(1);
        assertThat(sink.count())
                .as("归档后活动区只剩余下未归档的事件")
                .isEqualTo(1L);
        assertThat(sink.archivedCount())
                .as("归档区必须记录被归档的事件数")
                .isEqualTo(1L);
    }

    /**
     * 归档后的事件仍必须可查。
     *
     * @param sinkFactory 实现工厂
     */
    public static void archivedEventsRemainSearchable(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, TARGET, base));
        sink.archiveBefore(base.plusSeconds(1800));

        List<AuditEvent> found = sink.searchArchived(ACTOR, TARGET, null, null, null);

        assertThat(found)
                .as("归档不得丢记录 —— 归档后仍必须可查")
                .hasSize(1);
    }

    /**
     * 计数必须反映活动区事件数。
     *
     * @param sinkFactory 实现工厂
     */
    public static void countReflectsActiveEvents(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, TARGET, Instant.now()));
        sink.append(event(ACTOR, AuditAction.RUN_FAILED, TARGET, Instant.now()));

        assertThat(sink.count())
                .as("活动区计数必须等于已追加的事件数")
                .isEqualTo(2L);
    }

    /**
     * 检索条件中的空白值表示「不限」，不得过滤掉全部记录。
     *
     * @param sinkFactory 实现工厂
     */
    public static void blankSearchArgumentsDoNotFilterEverything(
            Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        sink.append(event(ACTOR, AuditAction.RUN_SUCCEEDED, TARGET, Instant.now()));

        List<AuditEvent> found = sink.search("  ", "  ", null, null, null);

        assertThat(found)
                .as("空白检索条件表示不限 —— 不得把记录全部滤掉")
                .hasSize(1);
    }

    /**
     * 审计落地的降级标记必须被声明。
     *
     * @param sinkFactory 实现工厂
     */
    public static void auditDegradationStateIsDeclared(Supplier<AuditSinkPort> sinkFactory) {
        AuditSinkPort sink = sinkFactory.get();
        String degraded = sink.capability().attribute(AuditSinkPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    // ==================== 评估数据集 ====================

    /**
     * 执行全部评估数据集契约断言。
     *
     * @param datasetFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verifyEvalDataset(Supplier<EvalDatasetPort> datasetFactory) {
        assertThat(datasetFactory).as("实现工厂不能为空").isNotNull();
        currentVersionIsReadable(datasetFactory);
        currentDatasetLoadsWithoutVersion(datasetFactory);
        versionsAreListed(datasetFactory);
        unknownVersionLoadsAsEmpty(datasetFactory);
        blankVersionSampleIsRejected();
        evalDegradationStateIsDeclared(datasetFactory);
    }

    /**
     * 当前版本必须可读。
     *
     * @param datasetFactory 实现工厂
     */
    public static void currentVersionIsReadable(Supplier<EvalDatasetPort> datasetFactory) {
        EvalDatasetPort dataset = datasetFactory.get();

        assertThat(dataset.currentVersion())
                .as("当前数据集版本必须可读 —— 否则评估结果无法标注用的是哪版数据")
                .isPresent();
    }

    /**
     * 不指定版本时必须加载当前版本。
     *
     * @param datasetFactory 实现工厂
     */
    public static void currentDatasetLoadsWithoutVersion(Supplier<EvalDatasetPort> datasetFactory) {
        EvalDatasetPort dataset = datasetFactory.get();

        assertThat(dataset.load(null))
                .as("空版本号表示加载当前版本")
                .isPresent();
        assertThat(dataset.load(""))
                .as("空版本号表示加载当前版本")
                .isPresent();
    }

    /**
     * 版本清单必须可列。
     *
     * @param datasetFactory 实现工厂
     */
    public static void versionsAreListed(Supplier<EvalDatasetPort> datasetFactory) {
        EvalDatasetPort dataset = datasetFactory.get();

        assertThat(dataset.versions())
                .as("版本清单不得为 null")
                .isNotNull()
                .contains(dataset.currentVersion().orElseThrow());
    }

    /**
     * 不存在的版本必须加载为空而非报错。
     *
     * @param datasetFactory 实现工厂
     */
    public static void unknownVersionLoadsAsEmpty(Supplier<EvalDatasetPort> datasetFactory) {
        EvalDatasetPort dataset = datasetFactory.get();

        assertThat(dataset.load("no-such-version"))
                .as("不存在的版本必须加载为空")
                .isEmpty();
    }

    /**
     * 空白样本标识必须被拒绝。
     */
    public static void blankVersionSampleIsRejected() {
        assertThatThrownBy(() -> new EvalDatasetPort.EvalSample(
                "  ", INPUT, EXPECTED, java.util.Map.of()))
                .as("空白样本标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalDatasetPort.EvalSample(
                SAMPLE_ID, null, EXPECTED, java.util.Map.of()))
                .as("空样本输入必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 评估数据集的降级标记必须被声明。
     *
     * @param datasetFactory 实现工厂
     */
    public static void evalDegradationStateIsDeclared(Supplier<EvalDatasetPort> datasetFactory) {
        EvalDatasetPort dataset = datasetFactory.get();
        String degraded = dataset.capability().attribute(EvalDatasetPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    // ==================== 评估判定器 ====================

    /**
     * 执行全部评估判定器契约断言。
     *
     * @param judgeFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verifyEvalJudge(Supplier<EvalJudgePort> judgeFactory) {
        assertThat(judgeFactory).as("实现工厂不能为空").isNotNull();
        judgeResultCarriesReasonAndMetric(judgeFactory);
        scoreMustStayWithinNormalizedRange();
        supportedMetricsAreDeclared(judgeFactory);
        nullArgumentsAreRejected(judgeFactory);
        judgeDegradationStateIsDeclared(judgeFactory);
    }

    /**
     * 判定结果必须携带指标与理由。
     *
     * @param judgeFactory 实现工厂
     */
    public static void judgeResultCarriesReasonAndMetric(Supplier<EvalJudgePort> judgeFactory) {
        EvalJudgePort judge = judgeFactory.get();
        EvalDatasetPort.EvalSample sample = new EvalDatasetPort.EvalSample(
                SAMPLE_ID, INPUT, EXPECTED, java.util.Map.of());

        EvalJudgePort.JudgeResult result = judge.judge(sample, EXPECTED);

        assertThat(result.metric())
                .as("判定结果必须携带指标名 —— 否则跨判定器聚合无从下手")
                .isNotBlank();
        assertThat(result.reason())
                .as("判定结果必须携带理由 —— 评估的用途是诊断，不是刷榜")
                .isNotBlank();
        assertThat(result.score())
                .as("完全一致时分数应为满分")
                .isEqualTo(1.0d);
        assertThat(result.passed())
                .as("完全一致时必须判为通过")
                .isTrue();
    }

    /**
     * 分数必须落在归一化区间。
     */
    public static void scoreMustStayWithinNormalizedRange() {
        assertThatThrownBy(() -> new EvalJudgePort.JudgeResult("metric", 1.5d, "理由", true))
                .as("超过上界的分数必须被拒绝 —— 否则跨判定器聚合失去意义")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalJudgePort.JudgeResult("metric", -0.1d, "理由", true))
                .as("低于下界的分数必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new EvalJudgePort.JudgeResult("metric", 0.5d, "  ", true))
                .as("空白判定理由必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 支持的指标必须被声明。
     *
     * @param judgeFactory 实现工厂
     */
    public static void supportedMetricsAreDeclared(Supplier<EvalJudgePort> judgeFactory) {
        EvalJudgePort judge = judgeFactory.get();

        assertThat(judge.supportedMetrics())
                .as("支持的指标清单不得为 null")
                .isNotNull()
                .isNotEmpty();
    }

    /**
     * 空参数必须被拒绝。
     *
     * @param judgeFactory 实现工厂
     */
    public static void nullArgumentsAreRejected(Supplier<EvalJudgePort> judgeFactory) {
        EvalJudgePort judge = judgeFactory.get();
        EvalDatasetPort.EvalSample sample = new EvalDatasetPort.EvalSample(
                SAMPLE_ID, INPUT, EXPECTED, java.util.Map.of());

        assertThatThrownBy(() -> judge.judge(null, EXPECTED))
                .as("空样本必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> judge.judge(sample, null))
                .as("空实际产出必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 判定器的降级标记必须被声明。
     *
     * @param judgeFactory 实现工厂
     */
    public static void judgeDegradationStateIsDeclared(Supplier<EvalJudgePort> judgeFactory) {
        EvalJudgePort judge = judgeFactory.get();
        String degraded = judge.capability().attribute(EvalJudgePort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 构造契约测试用的审计事件。
     *
     * @param actor     操作主体
     * @param action    动作类型
     * @param target    目标对象
     * @param occurredAt 发生时刻
     * @return 审计事件
     */
    public static AuditEvent event(
            String actor, AuditAction action, String target, Instant occurredAt) {
        return new AuditEvent(
                "contract-tenant", actor, action, target,
                AuditResult.SUCCESS, "契约测试细节", occurredAt);
    }

    // ==================== 指标采集 ====================

    /**
     * 执行全部指标采集契约断言。
     *
     * <p><b>为什么写入能力要单独传入</b>：
     * 指标采集端口是<b>只读</b>的（采集、拉取历史）——
     * 「写入」是平台侧指标出口的职责，不是采集端口的。
     * 若把写入塞进端口契约，端口就从「读指标的出口」变成了
     * 「指标的写入器」，职责会混。
     *
     * <p><b>为什么用「实例 + 写入函数」成对传入</b>：
     * 写入函数必须作用于<b>契约正在断言的那一个实例</b> ——
     * 若写入函数绑在另一个实例上，写入的数据根本不在被断言的实例里，
     * 「已记录的指标能采集到」这条断言就永远失败或永远空跑。
     * 把两者打成一个不可分割的 fixture，绑定关系由构造时就固定。
     *
     * @param fixtureFactory 产出「实例 + 写入函数」对的工厂；不可为 {@code null}
     */
    public static void verifyMetrics(Supplier<MetricsFixture> fixtureFactory) {
        assertThat(fixtureFactory).as("实现工厂不能为空").isNotNull();
        recordedMetricCanBeCollected(fixtureFactory);
        unknownMetricCollectsAsEmpty(fixtureFactory);
        historyIsOrderedByTime(fixtureFactory);
        historyRespectsTheTimeWindow(fixtureFactory);
        metricNamesAreListed(fixtureFactory);
        blankArgumentsAreRejectedForMetrics(fixtureFactory);
        metricsDegradationStateIsDeclared(fixtureFactory);
    }

    /**
     * 指标采集的测试夹具 —— 被断言的实例与作用于它的写入函数。
     *
     * @param source      被断言的指标采集实现；不可为 {@code null}
     * @param sampleWriter 写入采样点的函数；不可为 {@code null}
     */
    public record MetricsFixture(
            MetricsSourcePort source,
            java.util.function.Consumer<MetricsSourcePort.MetricSample> sampleWriter) {

        /**
         * 规范化构造：校验两项均非空。
         *
         * @throws IllegalArgumentException 任一字段为 {@code null} 时抛出
         */
        public MetricsFixture {
            if (source == null) {
                throw new IllegalArgumentException("被断言的指标采集实现不能为空");
            }
            if (sampleWriter == null) {
                throw new IllegalArgumentException("采样点写入函数不能为空");
            }
        }
    }

    /**
     * 已记录的指标必须能被采集。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void recordedMetricCanBeCollected(Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 42.0d, Instant.now(), java.util.Map.of()));

        assertThat(fixture.source().collect(METRIC_NAME))
                .as("已记录的指标必须能采集到当前值")
                .isPresent()
                .get()
                .extracting(MetricsSourcePort.MetricSample::value)
                .isEqualTo(42.0d);
    }

    /**
     * 未记录的指标必须采集为空而非报错。
     *
     * <p><b>为什么「没有这个指标」不是故障</b>：
     * 降级实现不预置任何假指标 ——
     * 「指标不存在」与「采集失败」必须可区分，
     * 否则调用方会把「没数据」当成「负载为 0」。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void unknownMetricCollectsAsEmpty(Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();

        assertThat(fixture.source().collect("no-such-metric"))
                .as("不存在的指标必须采集为空 —— 不得编造数值")
                .isEmpty();
    }

    /**
     * 历史序列必须按时间升序。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void historyIsOrderedByTime(Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 3.0d, base.plusSeconds(20), java.util.Map.of()));
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 1.0d, base, java.util.Map.of()));
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 2.0d, base.plusSeconds(10), java.util.Map.of()));

        List<MetricsSourcePort.MetricSample> history = fixture.source()
                .history(METRIC_NAME, base.minusSeconds(1), base.plusSeconds(60));

        assertThat(history)
                .as("历史序列必须按时间升序")
                .extracting(MetricsSourcePort.MetricSample::value)
                .containsExactly(1.0d, 2.0d, 3.0d);
    }

    /**
     * 历史序列必须遵守时间窗口。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void historyRespectsTheTimeWindow(Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 1.0d, base, java.util.Map.of()));
        fixture.sampleWriter().accept(new MetricsSourcePort.MetricSample(
                METRIC_NAME, 2.0d, base.plusSeconds(100), java.util.Map.of()));

        List<MetricsSourcePort.MetricSample> history = fixture.source()
                .history(METRIC_NAME, base.minusSeconds(1), base.plusSeconds(50));

        assertThat(history)
                .as("历史序列必须遵守时间窗口")
                .hasSize(1);
    }

    /**
     * 指标名清单必须可列。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void metricNamesAreListed(Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();

        assertThat(fixture.source().metricNames())
                .as("指标名清单不得为 null")
                .isNotNull();
    }

    /**
     * 空白参数必须被拒绝。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void blankArgumentsAreRejectedForMetrics(
            Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();

        assertThatThrownBy(() -> fixture.source().collect("  "))
                .as("空白指标名必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fixture.source().history(
                METRIC_NAME, null, Instant.now()))
                .as("空起始时刻必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 指标采集的降级标记必须被声明。
     *
     * @param fixtureFactory 夹具工厂
     */
    public static void metricsDegradationStateIsDeclared(
            Supplier<MetricsFixture> fixtureFactory) {
        MetricsFixture fixture = fixtureFactory.get();
        String degraded = fixture.source().capability()
                .attribute(MetricsSourcePort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }
}
