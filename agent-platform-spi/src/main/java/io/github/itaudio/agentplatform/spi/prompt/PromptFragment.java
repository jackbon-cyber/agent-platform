package io.github.itaudio.agentplatform.spi.prompt;

/**
 * 提示词片段：能力向装配上下文贡献的一段提示词内容。
 *
 * <p>能力<b>不直接改写</b>最终系统提示词 —— 它们只贡献片段，
 * 由合成器按 {@link PromptPriority} 的固定顺序统一渲染。
 * 这样合成结果只取决于片段内容与固定顺序，不受装配顺序影响。
 *
 * @param priority 片段优先级
 * @param content 片段内容；空白内容在合成时被跳过
 */
public record PromptFragment(PromptPriority priority, String content) {
}
