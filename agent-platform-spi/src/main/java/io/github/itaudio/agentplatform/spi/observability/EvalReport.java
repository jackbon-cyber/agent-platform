package io.github.itaudio.agentplatform.spi.observability;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 评估报告 —— 对样本集打分的结论。
 *
 * <p><b>空样本集不是通过</b>：
 * 「所有样本都通过」在空集合上逻辑为真，但在工程上是有害的真话 ——
 * 它会让质量门禁在一个从未运行过的样本集上放行。
 * 因此空集有独立结论 {@link Verdict#NO_SAMPLES}。
 *
 * @param total   样本总数
 * @param passed  通过数
 * @param failures 失败样本及原因
 */
public record EvalReport(int total, int passed, Map<String, String> failures) {

    /**
     * 构造并校验报告。
     *
     * @throws IllegalArgumentException 数字不自洽时抛出
     */
    public EvalReport {
        if (total < 0 || passed < 0) {
            throw new IllegalArgumentException("样本数不能为负");
        }
        if (passed > total) {
            throw new IllegalArgumentException(
                    "通过数不得大于总数: " + passed + " > " + total);
        }
        failures = failures == null ? Map.of() : Map.copyOf(failures);
        if (failures.size() != total - passed) {
            throw new IllegalArgumentException(
                    "失败明细数与「总数 - 通过数」不符: " + failures.size()
                            + " vs " + (total - passed));
        }
    }

    /**
     * 由样本集打分得出报告。
     *
     * @param samples 样本集
     * @return 报告
     */
    public static EvalReport score(Set<EvalSample> samples) {
        if (samples == null) {
            throw new IllegalArgumentException("样本集不能为空（无样本请传空集合）");
        }
        int passed = 0;
        Map<String, String> failures = new LinkedHashMap<>();
        for (EvalSample sample : samples) {
            if (sample.matched()) {
                passed++;
            } else {
                failures.put(sample.sampleId(), sample.failureReason() == null
                        ? "实际结果与期望不一致"
                        : sample.failureReason());
            }
        }
        return new EvalReport(samples.size(), passed, failures);
    }

    /**
     * 结论。
     *
     * @return 空样本 / 全部通过 / 存在失败
     */
    public Verdict verdict() {        if (total == 0) {
            return Verdict.NO_SAMPLES;
        }
        return failures.isEmpty() ? Verdict.ALL_PASSED : Verdict.HAS_FAILURES;
    }

    /**
     * 是否可用于放行。
     *
     * <p>只有「有样本且全部通过」才算通过。
     *
     * @return 可放行返回 {@code true}
     */
    public boolean acceptable() {
        return verdict() == Verdict.ALL_PASSED;
    }

    /**
     * 评估结论。
     */
    public enum Verdict {

        /** 没有样本：不能据此判断质量。 */
        NO_SAMPLES,

        /** 全部通过。 */
        ALL_PASSED,

        /** 存在失败。 */
        HAS_FAILURES
    }
}
