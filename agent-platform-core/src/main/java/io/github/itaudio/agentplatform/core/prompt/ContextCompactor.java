package io.github.itaudio.agentplatform.core.prompt;

import io.github.itaudio.agentplatform.spec.CompactionSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * 上下文压缩器 —— 按 Token 预算触发压缩，保留最近面向用户消息与稳定前缀。
 *
 * <p><b>为什么是 Token 预算而不是单纯消息条数</b>：一条工具输出可能占掉几万 Token，
 * 按条数计数会误判「还很短」；按 Token 估算才能在 100k 缓存窗口前及时压缩。
 * 旧的 {@code triggerMessages} 仍然生效，二者取先触发者，向后兼容。
 *
 * <p><b>稳定前缀不动</b>：压缩只重写历史段，系统提示词 / 工具目录 / 环境信息
 * 原样保留，因此 Prompt Cache 前缀不因压缩而失效。
 *
 * <p><b>用户可见消息优先保留</b>：{@code SendToUser} 的对外消息是用户理解任务进度的依据，
 * 压缩摘要不能把它们抹掉；按 {@code keepRecentUserMessages} 从尾部保留。
 *
 * <p><b>摘要由调用方提供</b>：真正的摘要生成依赖模型，本类只决定
 * 「何时压缩、压缩哪些、保留哪些、摘要放哪里」，不伪造一个本地拼接摘要冒充模型摘要。
 */
public final class ContextCompactor {

    /** 默认每条消息的 Token 估算系数 —— 按 UTF-8 字节数 / 4 近似。 */
    public static final int BYTES_PER_ESTIMATED_TOKEN = 4;

    /** 压缩结果。 */
    public record CompactionResult(
            boolean compacted,
            int estimatedTokens,
            List<String> preservedMessages,
            List<String> tailMessages,
            String summaryPrompt) {

        /**
         * 构造压缩结果并冻结列表。
         *
         * @param compacted          是否触发压缩
         * @param estimatedTokens    压缩前估算 Token 数
         * @param preservedMessages  保留的最近面向用户消息
         * @param tailMessages       保留的最近原始消息（含尾部上下文）
         * @param summaryPrompt      交给模型生成摘要的提示；未触发压缩时为空
         */
        public CompactionResult {
            preservedMessages = preservedMessages == null ? List.of() : List.copyOf(preservedMessages);
            tailMessages = tailMessages == null ? List.of() : List.copyOf(tailMessages);
            summaryPrompt = summaryPrompt == null ? "" : summaryPrompt;
        }

        /**
         * 返回压缩后的上下文序列 —— 摘要在前，用户可见消息与尾部消息在后。
         *
         * <p>调用方拿到摘要文本后把 {@code summary} 替换 {@code summaryPrompt} 即可。
         *
         * @param summary 模型生成的摘要文本
         * @return 压缩后的上下文；未压缩时原样返回尾部消息
         */
        public List<String> compactedContext(String summary) {
            if (!compacted) {
                return tailMessages;
            }
            List<String> result = new ArrayList<>();
            if (summary != null && !summary.isBlank()) {
                result.add("[历史摘要] " + summary.trim());
            }
            result.addAll(preservedMessages);
            result.addAll(tailMessages);
            return List.copyOf(result);
        }
    }

    /**
     * 判断是否需要压缩并给出需要摘要的历史与保留尾部。
     *
     * @param spec               压缩策略；为 {@code null} 时按缺省条数阈值
     * @param messages           当前对话消息（不含稳定前缀）
     * @param tokenEstimator     单条消息 Token 估算器；为 {@code null} 时按字节数 / 4 估算
     * @param userVisibleIndices 面向用户消息的下标集合（通常来自 SendToUser 投递）
     * @return 压缩决策与保留片段
     */
    public CompactionResult evaluate(
            CompactionSpec spec,
            List<String> messages,
            ToIntFunction<String> tokenEstimator,
            java.util.Set<Integer> userVisibleIndices) {
        CompactionSpec effective = spec == null ? new CompactionSpec(null, null) : spec;
        List<String> safeMessages = messages == null ? List.of() : messages;
        ToIntFunction<String> estimator = tokenEstimator == null
                ? text -> text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        / BYTES_PER_ESTIMATED_TOKEN
                : tokenEstimator;
        int totalTokens = 0;
        for (String message : safeMessages) {
            totalTokens += Math.max(1, estimator.applyAsInt(message));
        }
        boolean byTokens = effective.tokenBudgetEnabled()
                && totalTokens >= effective.triggerTokens();
        boolean byMessages = effective.triggerMessages() != null
                && safeMessages.size() >= effective.triggerMessages();
        if (!byTokens && !byMessages) {
            return new CompactionResult(false, totalTokens, List.of(), safeMessages, "");
        }

        int keepTail = effective.keepMessages() == null
                ? CompactionSpec.DEFAULT_KEEP_MESSAGES
                : effective.keepMessages();
        int tailStart = Math.max(0, safeMessages.size() - keepTail);

        // 保留最近若干条面向用户消息 —— 它们位于尾部之前时也要一并带回，
        // 否则用户会看到「我明明收到过进度，压缩后 Agent 却不记得」。
        int keepUser = effective.keepRecentUserMessages() == null
                ? CompactionSpec.DEFAULT_KEEP_RECENT_USER_MESSAGES
                : effective.keepRecentUserMessages();
        List<Integer> recentUser = new ArrayList<>();
        java.util.Set<Integer> visible = userVisibleIndices == null
                ? java.util.Set.of() : userVisibleIndices;
        for (int index = safeMessages.size() - 1; index >= 0 && recentUser.size() < keepUser; index--) {
            if (visible.contains(index) && !recentUser.contains(index) && index < tailStart) {
                recentUser.add(index);
            }
        }
        List<String> preserved = new ArrayList<>();
        for (int index : recentUser) {
            preserved.add(safeMessages.get(index));
        }
        // 按原始顺序输出保留的用户消息，保证时间线不被倒置。
        java.util.Collections.reverse(preserved);

        List<String> historyToSummarize = new ArrayList<>();
        for (int index = 0; index < tailStart; index++) {
            if (!recentUser.contains(index)) {
                historyToSummarize.add(safeMessages.get(index));
            }
        }
        String summaryPrompt = "请将以下历史对话压缩为简短摘要，"
                + "保留任务目标、已完成的决策、待办与关键约束；"
                + "不要重复已单独保留的用户可见消息：\n"
                + String.join("\n", historyToSummarize);
        return new CompactionResult(true, totalTokens, preserved,
                safeMessages.subList(tailStart, safeMessages.size()), summaryPrompt);
    }
}
