package io.github.itaudio.agentplatform.core.prompt;

import java.util.List;

/**
 * 六级压缩结果 —— 如实报告实际级别与压缩前后 Token 估算。
 *
 * @param messages 压缩后的消息序列（当前轮次原样保留）
 * @param levelApplied 实际应用到的级别（0 表示未压缩）
 * @param tokensBefore 压缩前估算 Token 数
 * @param tokensAfter 压缩后估算 Token 数
 */
public record SixLevelCompactionResult(
        List<CompactionMessage> messages, int levelApplied, int tokensBefore, int tokensAfter) {

    /** 构造并冻结消息列表。 */
    public SixLevelCompactionResult {
        messages = messages == null ? List.of() : List.copyOf(messages);
        if (levelApplied < 0 || levelApplied > 6) {
            throw new IllegalArgumentException("压缩级别必须在 [0, 6]: " + levelApplied);
        }
        if (tokensBefore < 0 || tokensAfter < 0) {
            throw new IllegalArgumentException("Token 估算不能为负");
        }
    }
}
