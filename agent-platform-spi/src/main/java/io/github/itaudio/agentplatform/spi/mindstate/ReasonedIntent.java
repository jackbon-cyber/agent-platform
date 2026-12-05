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
 * <p><b>为什么依据可以为空</b>：
 * 契约层<b>不</b>禁止空依据 ——
 * 「当前没有可用状态」是一个合法情形，产出的是一条<b>依据为空</b>的弱意图。
 * 是否禁止空依据属于<b>策略</b>（装配期按智能体定义的要求校验），
 * 不是契约层的形态问题；把它写死在契约里，
 * 降级实现就会被迫伪造依据 —— 那比没有依据更坏。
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
 * @param basisStateIds     依据的心智状态标识；不可为 {@code null}，空白项被过滤
 * @param degraded          本次推理是否由降级实现产出
 */
public record ReasonedIntent(
        String intentSummary,
        List<String> retrievalKeywords,
        List<String> basisStateIds,
        boolean degraded) {

    /**
     * 规范化构造：剔除空白项，并把 {@code null} 列表补齐为空列表。
     *
     * <p><b>为什么剔除空白项而不是整体拒绝</b>：
     * 关键词与依据标识来自模型输出与存储查询，
     * 混入一个空串是常态而非异常。
     * 整体拒绝会让一次推理因为一个空串<b>整条作废</b>；
     * 剔除则让有用的部分照常生效。
     * 而 {@code null} 补空列表（而非 {@code null}），
     * 是为了让下游不必处处判空 —— {@code null} 列表在契约里是最容易漏判的一种形态。
     *
     * @throws IllegalArgumentException 意图概述为 {@code null} 时抛出
     */
    public ReasonedIntent {
        if (intentSummary == null) {
            throw new IllegalArgumentException("意图概述不能为空");
        }
        retrievalKeywords = normalizeIdentifiers(retrievalKeywords);
        basisStateIds = normalizeIdentifiers(basisStateIds);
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
