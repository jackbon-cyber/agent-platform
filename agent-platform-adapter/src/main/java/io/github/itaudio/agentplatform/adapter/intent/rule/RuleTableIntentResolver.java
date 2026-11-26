package io.github.itaudio.agentplatform.adapter.intent.rule;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.intent.IntentResolution;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 规则表意图解析器 —— 第 4 层的<b>生产实现</b>。
 *
 * <p><b>它不是「测试替身」</b>：规则表驱动的意图识别是真实的实现形态
 * （离线演示、内网环境、模型不可用时的兜底），
 * 它与「模型驱动」是同一端口下的两种实现，而不是「真/假」之分。
 *
 * <p><b>匹配语义</b>：按规则顺序逐一尝试，
 * <b>首个命中者生效</b>（不合并多条规则）——
 * 「一个意图」的判定必须唯一，
 * 合并多条规则会让同一句话在不同规则集下得到不同置信度。
 *
 * <p><b>置信度是「命中强度」而不是编造的分数</b>：
 * 命中的模式是该规则<b>第一条</b>模式时给满分，
 * 命中后续模式时按位置递减 ——
 * 越靠后的模式越像兜底匹配。
 * 全部规则未命中则置信度为 0 且结果标记为兜底。
 *
 * <p><b>槽位提取用「模式内的具名占位符」</b>：
 * 模式里的 {@code {槽位名}} 即为该规则的槽位来源 ——
 * 命中时把捕获到的文本填进槽位，未捕获到则列入缺失槽位。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class RuleTableIntentResolver implements IntentResolverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.INTENT_RESOLVER_RULE;

    /** 端口标识。 */
    public static final String PORT_ID = IntentResolverPort.PORT_ID;

    /** 未命中任何模式时的兜底置信度。 */
    public static final double FALLBACK_CONFIDENCE = 0.0d;

    /** 命中第一条模式时的置信度。 */
    public static final double PRIMARY_PATTERN_CONFIDENCE = 1.0d;

    /** 命中后续模式时的置信度递减步长。 */
    public static final double CONFIDENCE_DECAY_STEP = 0.2d;

    /** 置信度下限 —— 命中再靠后的模式也不低于此值。 */
    public static final double MINIMUM_PATTERN_CONFIDENCE = 0.2d;

    /** 规则表。 */
    private final Constants.RuleTable ruleTable;

    /** 规则表是否已加载。 */
    private boolean rulesLoaded;

    /**
     * 以规则表创建。
     *
     * @param ruleTable 规则表；不可为 {@code null}
     * @throws IllegalArgumentException 规则表为 {@code null} 时抛出
     */
    public RuleTableIntentResolver(Constants.RuleTable ruleTable) {
        if (ruleTable == null) {
            throw new IllegalArgumentException("规则表不能为空");
        }
        this.ruleTable = ruleTable;
    }

    /**
     * 以规则条目创建。
     *
     * @param rules 规则条目清单；不可为 {@code null}
     * @throws IllegalArgumentException 规则条目清单为 {@code null} 时抛出
     */
    public RuleTableIntentResolver(List<Constants.Rule> rules) {
        this(Constants.ruleTable(rules));
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public void loadRules() {
        // 规则表在构造时已由调用方给出 ——
        // 加载这一步在这里的语义是「校验并标记就绪」，
        // 保证「未加载就不解析」的顺序约束在契约层成立。
        if (ruleTable.rules().isEmpty()) {
            throw new IntentResolverException(
                    "意图解析器 " + id() + " 的规则表为空 —— 无规则可用");
        }
        rulesLoaded = true;
    }

    @Override
    public IntentResolution resolve(String utterance) {
        if (utterance == null || utterance.isBlank()) {
            throw new IllegalArgumentException("用户输入不能为空");
        }
        if (!rulesLoaded) {
            throw new IntentResolverException(
                    "意图解析器 " + id() + " 的规则表尚未加载 —— 必须先调用 loadRules()");
        }
        String normalized = utterance.trim().toLowerCase(Locale.ROOT);
        for (Constants.Rule rule : ruleTable.rules()) {
            Constants.MatchOutcome outcome = match(rule, normalized);
            if (outcome != null) {
                return toResolution(rule, outcome);
            }
        }
        return IntentResolution.fallback(List.of());
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_SLOT_EXTRACTION, "true"));
    }

    /**
     * 判断规则是否命中输入，并提取槽位。
     *
     * @param rule       规则条目
     * @param normalized 已归一化的输入
     * @return 命中时返回匹配结果；未命中返回 {@code null}
     */
    private static Constants.MatchOutcome match(Constants.Rule rule, String normalized) {
        List<String> patterns = rule.patterns();
        for (int index = 0; index < patterns.size(); index++) {
            String pattern = patterns.get(index);
            Map<String, String> captured = captureSlots(pattern, normalized);
            if (captured == null) {
                continue;
            }
            double confidence = confidenceForPosition(index, patterns.size());
            return new Constants.MatchOutcome(confidence, captured);
        }
        return null;
    }

    /**
     * 计算命中第几个模式时的置信度。
     *
     * <p><b>为什么越靠后的模式置信度越低</b>：
     * 规则顺序本身承载优先级 ——
     * 第一条模式是「最典型」的表述，命中它说明识别很确定；
     * 命中靠后的模式说明是靠次要表述勉强对上的，置信度理应更低。
     * 若一律给满分，调用方就失去了「要不要追问」的依据。
     *
     * @param index        命中的模式序号（从 0 起）
     * @param patternCount 模式总数
     * @return 置信度
     */
    private static double confidenceForPosition(int index, int patternCount) {
        if (index == 0) {
            return PRIMARY_PATTERN_CONFIDENCE;
        }
        double confidence = PRIMARY_PATTERN_CONFIDENCE - CONFIDENCE_DECAY_STEP * index;
        return Math.max(MINIMUM_PATTERN_CONFIDENCE, confidence);
    }

    /**
     * 按「模式中的具名占位符」提取槽位。
     *
     * <p><b>返回 {@code null} 表示模式未命中</b>，
     * 返回空映射表示<b>命中但没有任何槽位</b> ——
     * 两者语义不同，不能混为一谈。
     *
     * @param pattern    模式文本
     * @param normalized 已归一化的输入
     * @return 命中时返回槽位捕获结果；未命中返回 {@code null}
     */
    private static Map<String, String> captureSlots(String pattern, String normalized) {
        int placeholderStart = pattern.indexOf('{');
        if (placeholderStart < 0) {
            // 无占位符的模式是「包含即命中」。
            return normalized.contains(pattern) ? Map.of() : null;
        }
        String prefix = pattern.substring(0, placeholderStart);
        if (!normalized.contains(prefix)) {
            return null;
        }
        int placeholderEnd = pattern.indexOf('}', placeholderStart);
        if (placeholderEnd < 0) {
            throw new IllegalStateException("规则模式中的槽位占位符未闭合: " + pattern);
        }
        String slotName = pattern.substring(placeholderStart + 1, placeholderEnd);
        String suffix = pattern.substring(placeholderEnd + 1);
        int valueStart = normalized.indexOf(prefix) + prefix.length();
        int valueEnd = suffix.isEmpty()
                ? normalized.length()
                : normalized.indexOf(suffix, valueStart);
        if (valueEnd < 0) {
            valueEnd = normalized.length();
        }
        String captured = normalized.substring(valueStart, valueEnd).trim();
        Map<String, String> capturedSlots = new LinkedHashMap<>();
        if (captured.isEmpty()) {
            // 捕获到空串时<b>不</b>填槽位 ——
            // 空串不是「捕获到了值」，而是「这里本该有值却没有」。
            // 若把它填进槽位，该槽位就不会出现在缺失清单里，
            // 调用方就会以为槽位已经齐备 —— 那正是澄清机制要防的情况。
            return capturedSlots;
        }
        capturedSlots.put(slotName, captured);
        return capturedSlots;
    }

    /**
     * 把匹配结果转为意图解析结果。
     *
     * @param rule    规则条目
     * @param outcome 匹配结果
     * @return 意图解析结果
     */
    private static IntentResolution toResolution(
            Constants.Rule rule, Constants.MatchOutcome outcome) {
        Map<String, Object> slots = new LinkedHashMap<>(outcome.capturedSlots());
        List<String> missingSlots = rule.requiredSlots().stream()
                .filter(slot -> !slots.containsKey(slot))
                .toList();
        return new IntentResolution(
                rule.intentId(),
                outcome.confidence(),
                slots,
                missingSlots,
                false);
    }
}
