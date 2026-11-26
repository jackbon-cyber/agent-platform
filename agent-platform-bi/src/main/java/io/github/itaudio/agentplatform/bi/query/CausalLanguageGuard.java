package io.github.itaudio.agentplatform.bi.query;

import java.util.List;
import java.util.Locale;

/**
 * 因果表述护栏 —— 阻止把「相关」表述成「因果」。
 *
 * <p><b>为什么这条约束要落在代码里而不是提示词里</b>：
 * 提示词是<b>建议</b>，代码是<b>约束</b>。
 * 取数结论一旦被业务方当成决策依据，
 * 「投放带来增长」和「投放与增长同时上涨」之间是能级差 ——
 * 后者不能支撑投入决策，前者却会被当成支撑。
 * 这条约束一旦只写在提示词里，模型在别的提示词下、或在长上下文里忘了这条，就失效了。
 * 而 spec 要求它「有对应的防回归用例」——
 * 只有落在代码里才谈得上「防回归」。
 *
 * <p><b>为什么拦截而不是改写</b>：
 * 静默改写会让输出与模型的判断不一致 ——
 * 用户看到的句子和模型实际想说的不是一回事，
 * 那比直接失败更危险。失败是可诊断的。
 */
public final class CausalLanguageGuard {

    /**
     * 因果性措辞 —— 出现即视为把相关性表述成了因果。
     *
     * <p><b>为什么是词表而不是语法分析</b>：
     * 因果表述的形态极多（「导致了」「使得」「带来了」「驱动了」），
     * 而本护栏的定位是<b>低成本高召回</b>的兜底：
     * 它宁可多拦一些，也不让明显的因果断言流出去。
     * 真正的「相关不等于因果」教育属于<b>输出规范与课程</b>的职责。
     */
    public static final List<String> CAUSAL_MARKERS = List.of(
            "导致", "造成了", "使得", "带来了", "驱动了", "促进了", "决定了",
            "因为", "因此", "所以", "归因于", "是销量的原因");

    /**
     * 校验一段文本不含因果性措辞。
     *
     * @param text 待校验的文本；不可为 {@code null}
     * @throws IllegalArgumentException 文本为 {@code null} 时抛出
     * @throws CausalLanguageViolationException 含因果性措辞时抛出
     */
    public void assertNoCausalClaim(String text) {
        if (text == null) {
            throw new IllegalArgumentException("待校验文本不能为空");
        }
        String lowerCased = text.toLowerCase(Locale.ROOT);
        for (String marker : CAUSAL_MARKERS) {
            if (lowerCased.contains(marker.toLowerCase(Locale.ROOT))) {
                throw new CausalLanguageViolationException(marker, text);
            }
        }
    }

    /**
     * 判断一段文本是否含因果性措辞。
     *
     * @param text 待校验的文本；不可为 {@code null}
     * @return 含因果性措辞时为 {@code true}
     */
    public boolean containsCausalClaim(String text) {
        if (text == null) {
            throw new IllegalArgumentException("待校验文本不能为空");
        }
        String lowerCased = text.toLowerCase(Locale.ROOT);
        for (String marker : CAUSAL_MARKERS) {
            if (lowerCased.contains(marker.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 因果表述违规异常。
     */
    public static class CausalLanguageViolationException extends RuntimeException {

        /** 触发的措辞。 */
        private final String marker;

        /**
         * 以措辞与原文构造。
         *
         * @param marker 触发的措辞
         * @param text   被拒绝的文本
         */
        public CausalLanguageViolationException(String marker, String text) {
            super("文本含因果性表述「" + marker + "」，相关不等于因果: " + text);
            this.marker = marker;
        }

        /**
         * 取触发的措辞。
         *
         * @return 措辞
         */
        public String marker() {
            return marker;
        }
    }
}
