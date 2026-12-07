package io.github.itaudio.agentplatform.adapter.mindstate.intent;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.mindstate.IntentReasoningPort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.mindstate.ReasonedIntent;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 意图推理的<b>降级实现</b> —— 不依赖模型，靠规则拼出一条结构完整的意图。
 *
 * <p><b>为什么降级不能返回空</b>：
 * 模型抖动、超时、限流都会让模型不可用。
 * 若降级路径返回空意图，整条记忆链路会在这些时刻<b>静默失效</b> ——
 * 用户看到的是「agent 突然不记得我了」，且没有任何报错指向原因。
 * 那比效果打折严重得多：打折是<b>可见</b>的，静默失效是<b>不可见</b>的。
 *
 * <p><b>但降级也绝不能产出无依据的意图</b>：
 * 「没有意图」与「意图没有依据」是两件事，不能混成同一个形态。
 * 冷启动（一条状态都没有）时正确表达是<b>缺席</b> ——
 * {@link Optional#empty()} ——
 * 而不是造一条依据为空的意图去糊弄下游。
 * 于是本实现只在<b>确实有可引用的状态</b>时产出意图。
 *
 * <p><b>为什么降级事实长在意图身上</b>：
 * 意图是这次推理<b>唯一的产物</b>。
 * 降级标记长在它身上，它才会跟着走到下游；
 * 只写日志的话，下游看到的就是一条「正常」的意图，
 * 降级就变成了静默的。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FallbackIntentReasoningAdapter implements IntentReasoningPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_INTENT_FALLBACK;

    /** 端口标识。 */
    public static final String PORT_ID = IntentReasoningPort.PORT_ID;

    /** 关键词的最短长度 —— 短于此的词在检索里几乎没有区分度。 */
    private static final int MIN_KEYWORD_LENGTH = 2;

    /** 关键词的数量上限 —— 关键词过多会让检索通道的查询失焦。 */
    private static final int MAX_KEYWORDS = 8;

    /** 依据状态的数量上限 —— 引用太多依据会让「为什么这样想」难以回答。 */
    private static final int MAX_BASIS_STATES = 3;

    /** 意图概述模板 —— 降级时用固定模板说明「此刻要围绕什么回忆」。 */
    private static final String INTENT_SUMMARY_TEMPLATE = "需要围绕当前话题回忆相关经历";

    /** 意图概述里附带的上下文摘要长度上限 —— 过长会挤掉概述本身的信息量。 */
    private static final int CONTEXT_SUMMARY_LIMIT = 40;

    @Override
    public Optional<ReasonedIntent> reason(
            String currentContext,
            String persona,
            List<MindStateRecord> accessibleStates,
            Instant now) {
        if (currentContext == null) {
            throw new IllegalArgumentException("当前对话上下文不能为空");
        }
        if (accessibleStates == null) {
            throw new IllegalArgumentException("可访问的心智状态不能为空");
        }
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }

        // 时间截断必须发生在构造意图之前 ——
        // 晚于「此刻」的状态尚未发生，把它当作依据就是使用未来信息。
        List<MindStateRecord> usable = usableStates(accessibleStates, now);
        if (usable.isEmpty()) {
            // 没有可引用的状态 ⇒ 没有意图 —— 不是「无依据的意图」。
            return Optional.empty();
        }

        return Optional.of(new ReasonedIntent(
                intentSummary(currentContext),
                retrievalKeywords(currentContext),
                basisStateIds(usable),
                true));
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                PRODUCES_STRUCTURED_INTENT, "true",
                SUPPORTS_BASIS_ANNOTATION, "true",
                REASONING_COST_LEVEL, "light"));
    }

    /**
     * 筛出发生时间不晚于「此刻」的状态。
     *
     * <p><b>为什么在这里截断而不是交给调用方</b>：
     * 「不使用未来信息」是本端口<b>自己的</b>纪律。
     * 若由调用方负责，每个调用方都要记得做这件事 ——
     * 漏一个就是一处静默的违规。
     * 放在端口内部，纪律才<b>无处可漏</b>。
     *
     * @param states 全部可访问状态
     * @param now    当前时刻
     * @return 发生时间不晚于 {@code now} 的状态；按发生时间倒序
     */
    private static List<MindStateRecord> usableStates(
            List<MindStateRecord> states, Instant now) {
        List<MindStateRecord> usable = new ArrayList<>();
        for (MindStateRecord state : states) {
            if (state != null && !state.createdAt().isAfter(now)) {
                usable.add(state);
            }
        }
        usable.sort(Comparator.comparing(MindStateRecord::createdAt).reversed());
        return usable;
    }

    /**
     * 构造意图概述 —— 固定模板加上当前话题的摘要。
     *
     * <p><b>为什么降级也给出概述</b>：
     * 概述是下游判断「这次检索想找什么」的依据。
     * 降级时我们并不知道得更细，但「围绕当前话题回忆」这个方向是确定的 ——
     * 省略概述会让下游拿到一条残缺的意图。
     *
     * @param currentContext 当前对话上下文
     * @return 意图概述
     */
    private static String intentSummary(String currentContext) {
        String trimmed = currentContext.trim();
        if (trimmed.isEmpty()) {
            return INTENT_SUMMARY_TEMPLATE;
        }
        String excerpt = trimmed.length() <= CONTEXT_SUMMARY_LIMIT
                ? trimmed
                : trimmed.substring(0, CONTEXT_SUMMARY_LIMIT);
        return INTENT_SUMMARY_TEMPLATE + "：" + excerpt;
    }

    /**
     * 从当前上下文抽取检索关键词。
     *
     * <p><b>为什么按非字母数字切分</b>：
     * 中文没有空格分词，而关键词通道需要的是<b>可直接送进检索</b>的片段。
     * 按 Unicode 的「字与词」切分，
     * 是零依赖前提下能给出的最朴素而有效的切法。
     *
     * <p><b>为什么去重</b>：
     * 同一个词出现两次会让关键词权重虚高，
     * 而它对检索没有任何额外贡献。
     *
     * @param currentContext 当前对话上下文
     * @return 关键词清单；切不出关键词时返回空列表
     */
    private static List<String> retrievalKeywords(String currentContext) {
        Set<String> keywords = new LinkedHashSet<>();
        for (String token : currentContext.split("[^\\p{L}\\p{N}]+")) {
            String trimmed = token.trim();
            if (trimmed.length() < MIN_KEYWORD_LENGTH) {
                continue;
            }
            keywords.add(trimmed);
            if (keywords.size() >= MAX_KEYWORDS) {
                break;
            }
        }
        return List.copyOf(keywords);
    }

    /**
     * 取依据的状态标识 —— 最近的几条。
     *
     * <p><b>为什么取最近而不是置信度最高的</b>：
     * 降级路径没有推理能力去权衡置信度，
     * 而「最近发生的判断」是与当前话题最相关的那些 ——
     * 这是一个不需要模型就能给出的、诚实的选择。
     *
     * @param usable 已按时间倒序排列的可引用状态
     * @return 依据状态标识清单
     */
    private static List<String> basisStateIds(List<MindStateRecord> usable) {
        List<String> basis = new ArrayList<>();
        for (MindStateRecord state : usable) {
            if (basis.size() >= MAX_BASIS_STATES) {
                break;
            }
            basis.add(state.id());
        }
        return List.copyOf(basis);
    }
}
