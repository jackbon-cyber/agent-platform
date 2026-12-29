// d:\myproject\agent-platform\agent-platform-server\src\main\java\io\github\itaudio\agentplatform\server\service\EvalRunService.java
package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import java.util.ArrayList;
import java.util.List;

/**
 * 评估运行时服务 —— 逐条真实产出后打分，空集不报通过，失败样本沉淀回数据集。
 *
 * <p><b>为什么逐条真实调用智能体而不是只读数据集打分</b>：
 * 评估要回答「当前智能体在这些输入上产出什么」；
 * 只对着期望答案空打分，等于没测被测对象。
 * 每条样本经 {@link AgentRunner} 真实执行，再由判定器打分。
 *
 * <p><b>空集不是通过</b>：没有任何样本时「通过率」没有意义，
 * 报告 {@code passed = false} 并给出原因，避免把「没测」误报成「全过」。
 */
public final class EvalRunService {

    /** 智能体执行端口 —— 默认实现委托运行时，本类型不关心装配细节，便于单测。 */
    @FunctionalInterface
    public interface AgentRunner {

        /**
         * 执行一次智能体调用。
         *
         * @param agentName 智能体名称
         * @param version   版本号；可为空表示当前生效版本
         * @param sessionId 会话标识
         * @param input     输入文本
         * @return 智能体输出文本
         */
        String run(String agentName, String version, String sessionId, String input);
    }

    /** 数据集端口。 */
    private final EvalDatasetPort datasetPort;

    /** 判定器端口。 */
    private final EvalJudgePort judgePort;

    /** 智能体执行器。 */
    private final AgentRunner runner;

    /**
     * 构造评估服务。
     *
     * @param datasetPort 数据集端口
     * @param judgePort   判定器端口
     * @param runner      智能体执行器
     * @throws IllegalArgumentException 任一依赖为空时抛出
     */
    public EvalRunService(EvalDatasetPort datasetPort, EvalJudgePort judgePort, AgentRunner runner) {
        if (datasetPort == null || judgePort == null || runner == null) {
            throw new IllegalArgumentException("评估数据集、判定器与执行器不能为空");
        }
        this.datasetPort = datasetPort;
        this.judgePort = judgePort;
        this.runner = runner;
    }

    /**
     * 运行一次评估。
     *
     * @param agentName      智能体名称
     * @param version        智能体版本号；可为空
     * @param datasetVersion 数据集版本号；为空表示当前版本
     * @return 评估报告
     */
    public EvalReport run(String agentName, String version, String datasetVersion) {
        EvalDatasetPort.EvalDataset dataset = datasetPort.load(datasetVersion)
                .orElseGet(() -> new EvalDatasetPort.EvalDataset(
                        datasetVersion == null || datasetVersion.isBlank()
                                ? datasetPort.currentVersion().orElse("unknown") : datasetVersion,
                        List.of()));
        List<SampleResult> results = new ArrayList<>();
        List<EvalDatasetPort.EvalSample> failures = new ArrayList<>();
        double scoreSum = 0.0d;
        int passedCount = 0;
        var iterator = dataset.samples();
        while (iterator.hasNext()) {
            EvalDatasetPort.EvalSample sample = iterator.next();
            String actual;
            try {
                actual = runner.run(agentName, version, "eval-" + sample.sampleId(), sample.input());
            } catch (RuntimeException failure) {
                actual = "";
            }
            EvalJudgePort.JudgeResult judged;
            try {
                judged = judgePort.judge(sample, actual == null ? "" : actual);
            } catch (RuntimeException failure) {
                judged = new EvalJudgePort.JudgeResult("judgeError", 0.0d,
                        "判定失败: " + failure.getMessage(), false);
            }
            scoreSum += judged.score();
            if (judged.passed()) {
                passedCount++;
            } else {
                failures.add(sample);
            }
            results.add(new SampleResult(sample.sampleId(), judged.passed(), judged.score(),
                    judged.reason(), actual == null ? "" : actual));
        }
        int total = results.size();
        if (!failures.isEmpty()) {
            datasetPort.save(new EvalDatasetPort.EvalDataset(dataset.version(), failures));
        }
        boolean passed = total > 0 && passedCount == total;
        double average = total == 0 ? 0.0d : scoreSum / total;
        String note = total == 0 ? "评估数据集为空，未执行任何样本，不得视为通过" : "";
        return new EvalReport(agentName, version, dataset.version(), total, passedCount,
                total - passedCount, passed, average, note, List.copyOf(results));
    }

    /**
     * 单条样本评估结果。
     *
     * @param sampleId 样本标识
     * @param passed   是否通过
     * @param score    分数 [0,1]
     * @param reason   判定理由
     * @param actual   实际产出
     */
    public record SampleResult(String sampleId, boolean passed, double score, String reason, String actual) {
    }

    /**
     * 一次评估报告。
     *
     * @param agentName      智能体名称
     * @param version        智能体版本
     * @param datasetVersion 数据集版本
     * @param total          样本总数
     * @param passedCount    通过数
     * @param failedCount    失败数
     * @param passed         是否全部通过（空集为 false）
     * @param averageScore   平均分
     * @param note           说明（空集时非空）
     * @param results        逐条结果
     */
    public record EvalReport(
            String agentName,
            String version,
            String datasetVersion,
            int total,
            int passedCount,
            int failedCount,
            boolean passed,
            double averageScore,
            String note,
            List<SampleResult> results) {
    }
}
