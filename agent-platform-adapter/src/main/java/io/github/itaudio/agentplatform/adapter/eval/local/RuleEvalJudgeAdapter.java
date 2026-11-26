package io.github.itaudio.agentplatform.adapter.eval.local;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 规则判定器适配器 —— 评估判定器端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现</b>：spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 外部基准判定器不可用时平台 SHALL 使用降级实现而非直接失败。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} ——
 * 装配期据此知道当前装配的是降级实现，
 * 装配快照据此记录降级事实，降级因此<b>不静默</b>。
 *
 * <p><b>只做「精确匹配」与「包含匹配」两种规则判定</b>：
 * 降级判定器不假装自己能做语义相似度 ——
 * 语义判定需要模型，而降级实现的定义就是「没有外部依赖也能跑」。
 * 分数只在这两种规则下有意义。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class RuleEvalJudgeAdapter implements EvalJudgePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.EVAL_JUDGE_RULE;

    /** 端口标识。 */
    public static final String PORT_ID = EvalJudgePort.PORT_ID;

    /** 精确匹配指标的名称。 */
    public static final String EXACT_MATCH_METRIC = "exactMatch";

    /** 包含匹配指标的名称。 */
    public static final String CONTAINS_METRIC = "containsMatch";

    /** 判定阈值 —— 分数达到该值即判为通过。 */
    public static final double PASS_THRESHOLD = 1.0d;

    /** 本判定器支持的指标。 */
    private static final List<String> SUPPORTED_METRICS =
            List.of(EXACT_MATCH_METRIC, CONTAINS_METRIC);

    /**
     * 构造规则判定器。
     */
    public RuleEvalJudgeAdapter() {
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
    public JudgeResult judge(EvalDatasetPort.EvalSample sample, String actual) {
        if (sample == null) {
            throw new IllegalArgumentException("评估样本不能为空");
        }
        if (actual == null) {
            throw new IllegalArgumentException("实际产出不能为空");
        }
        // 开放题没有标准答案 —— 规则判定器无法给出有意义的分数，
        // 此时必须明确说「判定不了」，而不是给一个假装有意义的数字。
        if (sample.openEnded()) {
            return new JudgeResult(
                    EXACT_MATCH_METRIC,
                    0.0d,
                    "开放题样本无标准答案，规则判定器无法给出有效分数",
                    false);
        }
        String expected = sample.expected();
        if (Objects.equals(expected, actual)) {
            return new JudgeResult(
                    EXACT_MATCH_METRIC,
                    1.0d,
                    "实际产出与期望结果完全一致",
                    true);
        }
        if (expected.contains(actual) || actual.contains(expected)) {
            return new JudgeResult(
                    CONTAINS_METRIC,
                    0.5d,
                    "实际产出与期望结果存在包含关系但不完全一致",
                    false);
        }
        return new JudgeResult(
                EXACT_MATCH_METRIC,
                0.0d,
                "实际产出与期望结果不一致",
                false);
    }

    @Override
    public List<String> supportedMetrics() {
        return SUPPORTED_METRICS;
    }
}
