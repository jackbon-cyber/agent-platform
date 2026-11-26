package io.github.itaudio.agentplatform.bi.query;

/**
 * 取数结果的置信度标注。
 *
 * <p><b>为什么置信度必须与「降级建议」绑定</b>：
 * 标注「这个结果可信度低」而不管，用户拿到一个低置信度的数字，
 * 要么不用（白问一次），要么照用（比不给更糟 ——
 * 因为低置信度被当成了默认状态）。
 * 「放宽过滤条件或补充信息」这类<b>可操作</b>的建议，
 * 才让低置信度标注有意义。
 *
 * <p><b>为什么置信度越界要在构造期拒绝</b>：
 * 置信度落在 {@code [0,1]} 之外说明上游算错了。
 * 静默截断会把「算错了」变成「看起来正常但不可信」——
 * 恰好掩盖了最需要被发现的问题。
 *
 * @param value         置信度；取值区间 {@code [0, 1]}
 * @param lowConfidence 是否为低置信度；不可为 {@code null}
 * @param suggestion    降级建议；低置信度时不可为空白
 */
public record QueryConfidence(double value, boolean lowConfidence, String suggestion) {

    /**
     * 低置信度的判定阈值。
     *
     * <p>与意图解析的澄清阈值（{@code 0.5}）一致 ——
     * 「说不准就问一句 / 标出来」是同一条原则的两面。
     */
    public static final double LOW_CONFIDENCE_THRESHOLD = 0.5d;

    /** 默认降级建议 —— 低置信度且调用方未自定义建议时使用。 */
    public static final String DEFAULT_SUGGESTION = "可放宽过滤条件或补充维度后重试以提高置信度";

    /**
     * 规范化构造：校验置信度区间与建议的匹配关系。
     *
     * @throws IllegalArgumentException 置信度越界，或低置信度却没有建议时抛出
     */
    public QueryConfidence {
        if (value < 0.0d || value > 1.0d || Double.isNaN(value)) {
            throw new IllegalArgumentException("置信度必须落在 [0, 1] 区间: " + value);
        }
        if (lowConfidence && (suggestion == null || suggestion.isBlank())) {
            throw new IllegalArgumentException("低置信度结果必须携带降级建议");
        }
        suggestion = suggestion == null ? "" : suggestion.trim();
    }

    /**
     * 依据置信度构造标注 —— 低置信度时自动带上默认降级建议。
     *
     * @param value 置信度；取值区间 {@code [0, 1]}
     * @return 置信度标注
     * @throws IllegalArgumentException 置信度越界时抛出
     */
    public static QueryConfidence of(double value) {
        boolean low = value < LOW_CONFIDENCE_THRESHOLD;
        return new QueryConfidence(value, low, low ? DEFAULT_SUGGESTION : "");
    }

    /**
     * 依据置信度构造标注 —— 低置信度时带上自定义降级建议。
     *
     * @param value      置信度；取值区间 {@code [0, 1]}
     * @param suggestion 自定义降级建议；低置信度时不可为空白
     * @return 置信度标注
     * @throws IllegalArgumentException 置信度越界或低置信度却无建议时抛出
     */
    public static QueryConfidence of(double value, String suggestion) {
        boolean low = value < LOW_CONFIDENCE_THRESHOLD;
        String resolved = low ? suggestion : (suggestion == null ? "" : suggestion.trim());
        return new QueryConfidence(value, low, resolved);
    }
}
