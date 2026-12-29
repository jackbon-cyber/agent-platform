package io.github.itaudio.agentplatform.core.prompt;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 压力门控六级上下文压缩引擎。
 *
 * <p><b>为什么逐级而不是一步到位</b>：越往后的级别丢信息越多。
 * 工具结果省略（1 级）几乎无损，轮次摘要（2 级）会丢失细节，
 * 最老轮次淘汰（6 级）直接丢弃历史。若压力不高就用重手段，
 * 等于为省 token 牺牲任务连续性。因此每级执行后重新估算并达标即停。
 *
 * <p><b>当前轮次永不触碰</b>：{@code currentRoundStart} 之后的全部消息原样保留，
 * 它们是正在进行的那一轮，压缩它们会让智能体忘记自己刚说过什么。
 *
 * <p><b>不伪造摘要</b>：2 级需要摘要；摘要器未注入或对空历史无从下手时，
 * 本级退化为「保留最近一个已完成轮次的原文骨架」，绝不编造模型未产出的结论。
 * 六级后仍超限抛 {@link CompactionFailedException}，不返回超限上下文冒充成功。
 */
public final class PressureGatedSixLevelCompactor {

    /** 最高压缩级别。 */
    public static final int MAX_LEVEL = 6;

    private static final double LIGHT_PRESSURE = 0.70;
    private static final int ELIDED_TOOL_BODY_MAX_CHARS = 120;
    private static final int TRUNCATED_USER_MAX_CHARS = 200;
    private static final int ELIDED_ASSISTANT_MAX_CHARS = 80;

    private final int tokenTarget;
    private final CompactionSummarizer summarizer;

    /**
     * 构造引擎。
     *
     * @param tokenTarget 目标 Token 预算（估算口径：UTF-8 字节数 / 4）
     * @param summarizer 摘要器；可为 {@code null}（表示不生成摘要）
     * @throws IllegalArgumentException 目标不为正时抛出
     */
    public PressureGatedSixLevelCompactor(int tokenTarget, CompactionSummarizer summarizer) {
        if (tokenTarget <= 0) {
            throw new IllegalArgumentException("压缩目标 Token 必须为正: " + tokenTarget);
        }
        this.tokenTarget = tokenTarget;
        this.summarizer = summarizer;
    }

    /**
     * 压缩消息序列直到达标或六级耗尽。
     *
     * @param messages 完整消息序列（含当前轮次）
     * @param currentRoundStart 当前轮次起始下标（该下标起永不触碰）；越界时按全量历史处理
     * @return 压缩结果（含实际级别）
     * @throws CompactionFailedException 六级后仍超限时抛出
     */
    public SixLevelCompactionResult compress(
            List<CompactionMessage> messages, int currentRoundStart) {
        List<CompactionMessage> safe = messages == null ? List.of() : messages;
        int before = estimatedTokens(safe);
        if (before <= LIGHT_PRESSURE * tokenTarget) {
            return new SixLevelCompactionResult(safe, 0, before, before);
        }
        int boundary = Math.min(Math.max(currentRoundStart, 0), safe.size());
        List<CompactionMessage> working = new ArrayList<>(safe);
        for (int level = 1; level <= MAX_LEVEL; level++) {
            working = applyLevel(level, working, boundary);
            int after = estimatedTokens(working);
            if (after <= tokenTarget) {
                return new SixLevelCompactionResult(working, level, before, after);
            }
        }
        int afterAll = estimatedTokens(working);
        throw new CompactionFailedException(
                "context compression failed: target still exceeded after level " + MAX_LEVEL
                        + " (" + afterAll + " > " + tokenTarget + ")");
    }

    /** 按级别应用一种压缩策略（只触碰边界前的历史段）。 */
    private List<CompactionMessage> applyLevel(
            int level, List<CompactionMessage> messages, int boundary) {
        return switch (level) {
            case 1 -> elideToolBodies(messages, boundary);
            case 2 -> collapseHistory(messages, boundary);
            case 3 -> elideAssistantReasoning(messages, boundary);
            case 4 -> truncateHistoricalUser(messages, boundary);
            case 5 -> deduplicateToolResults(messages, boundary);
            case 6 -> evictOldestRounds(messages, boundary);
            default -> messages;
        };
    }

    /** 1 级：历史工具结果只保留首尾片段，长输出是 token 膨胀的主要来源。 */
    private List<CompactionMessage> elideToolBodies(List<CompactionMessage> messages, int boundary) {
        List<CompactionMessage> result = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            CompactionMessage message = messages.get(i);
            if (i < boundary && message.role() == CompactionRole.TOOL
                    && message.text().length() > ELIDED_TOOL_BODY_MAX_CHARS) {
                result.add(new CompactionMessage(
                        CompactionRole.TOOL, abbreviate(message.text(), ELIDED_TOOL_BODY_MAX_CHARS)));
            } else {
                result.add(message);
            }
        }
        return result;
    }

    /** 2 级：把历史折叠成摘要；无摘要器时不伪造，只保留最近两条历史骨架。 */
    private List<CompactionMessage> collapseHistory(List<CompactionMessage> messages, int boundary) {
        if (boundary <= 0) {
            return messages;
        }
        List<CompactionMessage> history = messages.subList(0, boundary);
        List<CompactionMessage> tail = messages.subList(boundary, messages.size());
        List<CompactionMessage> collapsed = new ArrayList<>();
        if (summarizer != null) {
            String summary = summarizer.summarize(List.copyOf(history));
            if (summary != null && !summary.isBlank()) {
                collapsed.add(new CompactionMessage(CompactionRole.SUMMARY, summary.trim()));
            } else {
                collapsed.addAll(recentSkeleton(history));
            }
        } else {
            collapsed.addAll(recentSkeleton(history));
        }
        collapsed.addAll(tail);
        return collapsed;
    }

    /** 无摘要器时的退化：只保留最近两条历史消息原文，不编造任何结论。 */
    private static List<CompactionMessage> recentSkeleton(List<CompactionMessage> history) {
        int from = Math.max(0, history.size() - 2);
        return new ArrayList<>(history.subList(from, history.size()));
    }

    /** 3 级：历史助手长推理截断为要点片段。 */
    private List<CompactionMessage> elideAssistantReasoning(
            List<CompactionMessage> messages, int boundary) {
        List<CompactionMessage> result = new ArrayList<>(messages.size());
        for (int i = 0; i < splitBoundary(messages, boundary); i++) {
            CompactionMessage message = messages.get(i);
            if (message.role() == CompactionRole.ASSISTANT
                    && message.text().length() > ELIDED_ASSISTANT_MAX_CHARS) {
                result.add(new CompactionMessage(
                        CompactionRole.ASSISTANT,
                        abbreviate(message.text(), ELIDED_ASSISTANT_MAX_CHARS)));
            } else {
                result.add(message);
            }
        }
        result.addAll(messages.subList(Math.min(splitBoundary(messages, boundary), messages.size()),
                messages.size()));
        return result;
    }

    /** 4 级：历史用户长文本截断（不影响当前轮次的用户输入）。 */
    private List<CompactionMessage> truncateHistoricalUser(
            List<CompactionMessage> messages, int boundary) {
        List<CompactionMessage> result = new ArrayList<>(messages.size());
        int split = Math.min(boundary, messages.size());
        for (int i = 0; i < messages.size(); i++) {
            CompactionMessage message = messages.get(i);
            if (i < split && message.role() == CompactionRole.USER
                    && message.text().length() > TRUNCATED_USER_MAX_CHARS) {
                result.add(new CompactionMessage(
                        CompactionRole.USER,
                        abbreviate(message.text(), TRUNCATED_USER_MAX_CHARS)));
            } else {
                result.add(message);
            }
        }
        return result;
    }

    /** 5 级：重复的工具结果只保留首次，后续替换为引用标记。 */
    private List<CompactionMessage> deduplicateToolResults(
            List<CompactionMessage> messages, int boundary) {
        Set<String> seen = new LinkedHashSet<>();
        List<CompactionMessage> result = new ArrayList<>(messages.size());
        int split = Math.min(boundary, messages.size());
        for (int i = 0; i < messages.size(); i++) {
            CompactionMessage message = messages.get(i);
            if (i < split && message.role() == CompactionRole.TOOL) {
                if (!seen.add(message.text())) {
                    result.add(new CompactionMessage(CompactionRole.TOOL, "[重复工具结果，已省略]"));
                    continue;
                }
            }
            result.add(message);
        }
        return result;
    }

    /** 6 级：淘汰最老的一半历史轮次，只保留靠后的历史与当前轮次。 */
    private List<CompactionMessage> evictOldestRounds(
            List<CompactionMessage> messages, int boundary) {
        int split = Math.min(boundary, messages.size());
        if (split <= 1) {
            return messages;
        }
        int keepFrom = split / 2;
        List<CompactionMessage> result = new ArrayList<>(messages.subList(keepFrom, split));
        result.addAll(messages.subList(split, messages.size()));
        return result;
    }

    /** 历史段与当前轮次的分界（当前轮次永不触碰的依据）。 */
    private static int splitBoundary(List<CompactionMessage> messages, int boundary) {
        return Math.min(boundary, messages.size());
    }

    private static String abbreviate(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        int head = maxChars / 2;
        int tail = maxChars - head;
        return text.substring(0, head) + "…(省略 " + (text.length() - maxChars)
                + " 字符)…" + text.substring(text.length() - tail);
    }

    /** Token 估算：与既有 ContextCompactor 同口径（UTF-8 字节数 / 4）。 */
    static int estimatedTokens(List<CompactionMessage> messages) {
        int total = 0;
        for (CompactionMessage message : messages) {
            int bytes = message.text().getBytes(StandardCharsets.UTF_8).length;
            total += Math.max(1, bytes / ContextCompactor.BYTES_PER_ESTIMATED_TOKEN);
        }
        return total;
    }
}
