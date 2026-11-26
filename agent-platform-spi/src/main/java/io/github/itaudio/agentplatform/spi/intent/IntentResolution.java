package io.github.itaudio.agentplatform.spi.intent;

import java.util.List;
import java.util.Map;

/**
 * 意图解析结果 —— 「这句话是什么意图、缺什么信息」的<b>值对象</b>。
 *
 * <p><b>为什么是值对象而不是一个布尔或枚举</b>：
 * 编排层需要的不只是「识别出哪个意图」，
 * 还有「有多少把握」「缺哪些槽位」「是不是兜底」三件事。
 * 把它们合在一起返回，编排层就不必多次调用解析器 ——
 * 而多次调用意味着<b>置信度与槽位可能来自不同的识别过程</b>，
 * 那样的结果自相矛盾。
 *
 * <p><b>缺失槽位与已填充槽位必须区分</b>：
 * {@link #missingSlots()} 是「需要但没有」，
 * {@link #slots()} 是「已经拿到」——
 * 两者混在一起，调用方就分不清「这项不需要」与「这项还没问到」。
 *
 * <p><b>兜底必须显式</b>：{@link #fallback()} 为 {@code true} 表示
 * 「没有匹配到任何规则，走的是兜底路径」。
 * 调用方据此决定是否追问，而不是把兜底结果当成正常识别 ——
 * 否则意图识别失败会表现为「识别成了某个奇怪意图」，而不是「没识别出来」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param intentId     意图标识；不可为空白
 * @param confidence   置信度；取值区间 {@code [0, 1]}
 * @param slots        已填充的槽位；缺省时视为空映射
 * @param missingSlots 缺失的槽位名清单；缺省时视为空列表
 * @param fallback     是否为兜底结果
 */
public record IntentResolution(
        String intentId,
        double confidence,
        Map<String, Object> slots,
        List<String> missingSlots,
        boolean fallback) {

    /**
     * 规范化构造：校验必填字段、冻结槽位映射与槽位清单。
     *
     * @throws IllegalArgumentException 意图标识为空白、置信度越界、
     *         槽位映射含空键或空值时抛出
     */
    public IntentResolution {
        if (intentId == null || intentId.isBlank()) {
            throw new IllegalArgumentException("意图标识不能为空");
        }
        if (confidence < 0.0d || confidence > 1.0d || Double.isNaN(confidence)) {
            throw new IllegalArgumentException("置信度必须落在 [0, 1] 区间: " + confidence);
        }
        if (slots != null) {
            for (Map.Entry<String, Object> entry : slots.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("槽位名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("槽位取值不能为空: " + entry.getKey());
                }
            }
        }
        if (missingSlots != null) {
            for (String missingSlot : missingSlots) {
                if (missingSlot == null) {
                    throw new IllegalArgumentException("缺失槽位清单不能含空元素");
                }
            }
        }
        intentId = intentId.trim();
        slots = slots == null ? Map.of() : Map.copyOf(slots);
        missingSlots = missingSlots == null ? List.of() : List.copyOf(missingSlots);
    }

    /**
     * 构造一个置信度达标、无缺失槽位的解析结果。
     *
     * @param intentId   意图标识
     * @param confidence 置信度
     * @param slots      已填充的槽位；可为 {@code null}
     * @return 解析结果
     */
    public static IntentResolution of(
            String intentId, double confidence, Map<String, Object> slots) {
        return new IntentResolution(intentId, confidence, slots, List.of(), false);
    }

    /**
     * 构造一个兜底解析结果 —— 没有匹配到任何规则。
     *
     * <p><b>为什么兜底必须显式构造</b>：
     * 让兜底走「正常的解析结果」路径，
     * 调用方就分不清「识别失败」与「识别成了某个意图」。
     *
     * @param missingSlots 缺失的槽位名清单；可为 {@code null}
     * @return 兜底解析结果
     */
    public static IntentResolution fallback(List<String> missingSlots) {
        return new IntentResolution(
                IntentResolverPort.Constants.FALLBACK_INTENT,
                0.0d,
                Map.of(),
                missingSlots,
                true);
    }

    /**
     * 判断本结果是否需要澄清 —— 置信度不足或存在缺失槽位。
     *
     * <p><b>为什么把「要不要澄清」的判断放在结果上</b>：
     * 阈值是<b>平台级</b>常量（{@code IntentResolverPort.Constants.CLARIFICATION_THRESHOLD}），
     * 由结果对象统一判定，编排层就不必各自复制一遍阈值比较 ——
     * 阈值一旦在多处漂移，同一句话会在不同分支得到不同的交互行为。
     *
     * @return 需要澄清返回 {@code true}
     */
    public boolean requiresClarification() {
        return fallback
                || confidence < IntentResolverPort.Constants.CLARIFICATION_THRESHOLD
                || !missingSlots.isEmpty();
    }
}
