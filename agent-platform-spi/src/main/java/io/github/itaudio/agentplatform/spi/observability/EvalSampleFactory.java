package io.github.itaudio.agentplatform.spi.observability;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 评估样本工厂 —— 把执行流水里的<b>失败</b>转成可回归的样本。
 *
 * <p><b>为什么是「导出」而不是「自动在线采样」</b>：
 * 样本会被长期保存用于回归比较。自动采样等于把生产数据持续复制进第二个地方，
 * 而脱敏是否到位、保留多久、谁能读，都需要先有答案。
 * 因此这里只提供<b>被显式调用</b>的导出：由人决定什么时候、导出哪些。
 *
 * <p><b>默认脱敏</b>：输入经 {@link RedactionPolicy} 处理后才进入样本。
 * 需要原文必须显式传入 {@link RedactionPolicy#recordingRaw()}，并会带上原文标记。
 *
 * <p><b>只导出有结论可比的调用</b>：
 * {@code UNKNOWN} / {@code TIMEOUT} 没有「实际结果」可断言 ——
 * 把「我们不知道」当成一个期望值写进样本，会让回归集永远通过。
 */
public final class EvalSampleFactory {

    /** 默认脱敏策略。 */
    private static final RedactionPolicy DEFAULT_POLICY = RedactionPolicy.defaults();

    private EvalSampleFactory() {
    }

    /**
     * 从调用流水导出评估样本 —— 使用默认脱敏策略。
     *
     * @param calls 调用流水；不可为 {@code null}
     * @return 样本列表（只含有可比较结论的调用）
     */
    public static List<EvalSample> fromCalls(List<ToolCallRecord> calls) {
        return fromCalls(calls, DEFAULT_POLICY);
    }

    /**
     * 从调用流水导出评估样本。
     *
     * <p><b>期望值取自工具标识</b>：同一工具在同一入参下的期望结果由回归集维护者决定，
     * 这里给不出「正确答案」，只能给出「发生了什么」。
     * 因此期望值留空串，实际值填真实输出，失败原因填状态说明 ——
     * 维护者据此把实际输出固化成期望值。
     *
     * @param calls  调用流水；不可为 {@code null}
     * @param policy 脱敏策略；不可为 {@code null}
     * @return 样本列表
     * @throws IllegalArgumentException 参数为空时抛出
     */
    public static List<EvalSample> fromCalls(
            List<ToolCallRecord> calls, RedactionPolicy policy) {
        if (calls == null) {
            throw new IllegalArgumentException("调用流水不能为空（无流水请传空列表）");
        }
        if (policy == null) {
            throw new IllegalArgumentException("脱敏策略不能为空");
        }
        Set<String> seenSampleIds = new LinkedHashSet<>();
        List<EvalSample> samples = new ArrayList<>();
        for (ToolCallRecord call : calls) {
            if (!isComparable(call)) {
                continue;
            }
            String sampleId = "sample-" + call.recordId();
            if (!seenSampleIds.add(sampleId)) {
                // 同一流水只导一次：重复样本会让回归分数被同一个用例反复加权。
                continue;
            }
            samples.add(new EvalSample(
                    sampleId,
                    "trace-" + call.instructionId(),
                    call.stepId(),
                    policy.forText(call.inputArgs()),
                    // 期望值暂为空串：正确答案要由回归集维护者审定，不能由本工厂猜。
                    "",
                    policy.forText(call.outputResult() == null ? "" : call.outputResult()),
                    failureReasonOf(call)));
        }
        return List.copyOf(samples);
    }

    /**
     * 该调用是否有可比较的结论。
     *
     * <p><b>未知与超时被排除</b>：它们连「实际结果是什么」都答不上。
     *
     * @param call 调用流水
     * @return 可导出返回 {@code true}
     */
    private static boolean isComparable(ToolCallRecord call) {
        return call.status() == ToolCallStatus.SUCCESS
                || call.status() == ToolCallStatus.FAILED
                || call.status() == ToolCallStatus.CANCELLED;
    }

    /**
     * 失败原因说明。
     *
     * <p>成功时为 {@code null} —— 样本契约里「成功必须没有失败原因」。
     *
     * @param call 调用流水
     * @return 失败原因；成功时为 {@code null}
     */
    private static String failureReasonOf(ToolCallRecord call) {
        if (call.status() == ToolCallStatus.SUCCESS) {
            return null;
        }
        return "工具 " + call.toolId() + " 的调用状态为 " + call.status();
    }

    /**
     * 把导出的样本与基线报告比较，判断是否回归。
     *
     * <p><b>为什么要与基线比而不是与「零失败」比</b>：
     * 回归集里本来就有已知失败的样本。要求零失败会让这条门禁永远红着，
     * 于是所有人都学会忽略它 —— 那比没有门禁更糟。
     *
     * @param current  本次报告；不可为 {@code null}
     * @param baseline 基线报告；不可为 {@code null}
     * @return 没有比基线更差时为空，否则为退步说明
     * @throws IllegalArgumentException 报告为空时抛出
     */
    public static java.util.Optional<String> regressionOf(EvalReport current, EvalReport baseline) {
        if (current == null || baseline == null) {
            throw new IllegalArgumentException("当前报告与基线报告都不能为空");
        }
        if (current.verdict() == EvalReport.Verdict.NO_SAMPLES) {
            // 没有样本不是「没退步」，而是「什么都没测」。
            return java.util.Optional.of("本次评估没有任何样本，回归结论不可信");
        }
        if (baseline.verdict() == EvalReport.Verdict.NO_SAMPLES) {
            return java.util.Optional.of("基线没有任何样本，无法判断是否退步");
        }
        if (current.passed() < baseline.passed()) {
            return java.util.Optional.of(
                    "通过数下降：基线 " + baseline.passed() + "/" + baseline.total()
                            + " → 本次 " + current.passed() + "/" + current.total());
        }
        return java.util.Optional.empty();
    }
}
