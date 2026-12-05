package io.github.itaudio.agentplatform.spi.mindstate;

import java.util.List;
import java.util.Objects;

/**
 * 一次<b>意图推理</b>的产出 —— 检索之前那段「此刻该想起什么」的判断。
 *
 * <p><b>为什么是结构化值对象而不是一段散文</b>：
 * 意图推理的产出要<b>直接喂给检索</b> ——
 * {@code retrievalKeywords} 进关键词通道，{@code basisStateIds} 进可追溯通道。
 * 散文无法构造查询，只能再加一层解析，
 * 而错误恰恰发生在解析层。
 * 结构化也让「可检查」落地：依据标注可以被逐项断言，
 * 无依据的意图可以被程序拒绝。
 *
 * <p><b>为什么无依据的意图不可表示</b>：
 * spec 明令「意图推理 SHALL 标注其依据的状态标识，
 * <b>SHALL NOT 产出无依据的意图</b>」。
 * 若契约允许依据为空，这条 SHALL 就只是一句<b>文档</b> ——
 * 实现漏标依据时，契约层既不拦、测试也无从断言，
 * 直到某天有人拿着一条「不知道凭什么」的意图去驱动检索。
 * 把它挡在构造期，「无依据的意图」就<b>在类型上不可表示</b>，
 * SHALL 才成为可执行的约束而非愿望。
 *
 * <p><b>那降级实现的「依据简化」落在哪里</b>：
 * 降级不是「没有依据」，而是<b>依据更少</b> ——
 * 降级实现引用它<b>实际用到</b>的那几条最近状态即可，
 * spec 的原话正是「结构完整但<b>依据简化</b>」，
 * task 卡的表述是「由当前轮关键词 + 最近状态维度构成」。
 * 只要引用的是真的用到的状态，就没有任何伪造，
 * 而「此刻一条状态都引不到」的正确表达是<b>没有意图</b>，
 * 由 {@link IntentReasoningPort#reason(String, String, List, Instant)} 返回空可选表达，
 * 不是造一条空依据的意图。
 *
 * <p><b>为什么降级事实由产出承载而不是只记在日志里</b>：
 * spec 明令「降级事实 SHALL 被显式记录，SHALL NOT 静默降级」。
 * 意图是这次推理<b>唯一的产物</b>，
 * 降级标记长在它身上，它才会跟着走到下游；
 * 只写日志的话，下游看到的就是一条「正常」的意图。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param intentSummary     意图概述 —— 此刻需要什么证据；不可为 {@code null}
 * @param retrievalKeywords 检索关键词；不可为 {@code null}，空白项被过滤
 * @param basisStateIds     依据的心智状态标识；不可为 {@code null}，空白项被过滤，
 *                           <b>过滤后不得为空</b>
 * @param degraded          本次推理是否由降级实现产出
 */
public record ReasonedIntent(
        String intentSummary,
        List<String> retrievalKeywords,
        List<String> basisStateIds,
        boolean degraded) {

    /**
     * 规范化构造：剔除空白项，把 {@code null} 列表补齐为空列表，并拒绝无依据的意图。
     *
     * <p><b>为什么剔除空白项而不是整体拒绝</b>：
     * 关键词与依据标识来自模型输出与存储查询，
     * 混入一个空串是常态而非异常。
     * 整体拒绝会让一次推理因为一个空串<b>整条作废</b>；
     * 剔除则让有用的部分照常生效。
     * 而 {@code null} 补空列表（而非 {@code null}），
     * 是为了让下游不必处处判空 —— {@code null} 列表在契约里是最容易漏判的一种形态。
     *
     * <p><b>为什么依据为空要拒绝</b>：
     * 「无依据的意图」SHALL NOT 被产出 —— 见类级 Javadoc。
     * <b>注意判定发生在过滤之后</b>：
     * 传入的列表里全是空白项，与传入空列表在语义上是一回事，
     * 都意味着「没有依据」。
     *
     * @throws IllegalArgumentException 意图概述为 {@code null}，
     *         或过滤后依据标识为空时抛出
     */
    public ReasonedIntent {
        if (intentSummary == null) {
            throw new IllegalArgumentException("意图概述不能为空");
        }
        retrievalKeywords = normalizeIdentifiers(retrievalKeywords);
        basisStateIds = normalizeIdentifiers(basisStateIds);
        if (basisStateIds.isEmpty()) {
            throw new IllegalArgumentException("意图必须标注依据的状态标识 —— 无依据的意图不得产出");
        }
    }

    /**
     * 剔除列表中的空白项并冻结为不可变列表。
     *
     * @param raw 原始列表；可为 {@code null}
     * @return 规范化后的不可变列表
     */
    private static List<String> normalizeIdentifiers(List<String> raw) {
        if (raw == null) {
            return List.of();
        }
        return raw.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .toList();
    }
}
