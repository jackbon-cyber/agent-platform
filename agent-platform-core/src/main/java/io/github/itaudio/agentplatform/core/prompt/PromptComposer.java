package io.github.itaudio.agentplatform.core.prompt;

import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 提示词合成器 —— 按固定优先级把能力贡献的片段渲染为最终系统提示词。
 *
 * <p>合成结果 SHALL <b>只</b>取决于输入片段的内容与 {@code PromptPriority} 的固定顺序，
 * SHALL NOT 受能力的装配顺序或注册顺序影响。为此本类使用<b>稳定排序</b>：
 * 同优先级的片段保持其传入的相对次序。
 *
 * <p>空白片段被跳过，不产生空行占位 —— 未启用的能力不得留下任何痕迹。
 *
 * @param fragments 待合成的片段
 */
public record PromptComposer(List<PromptFragment> fragments) {

    /**
     * 规范化构造：片段列表缺省时视为空列表。
     */
    public PromptComposer {
        fragments = fragments == null ? List.of() : List.copyOf(fragments);
    }

    /**
     * 渲染为最终系统提示词。
     *
     * @return 系统提示词文本；无有效片段时为空串
     */
    public String render() {
        List<PromptFragment> effective = new ArrayList<>(fragments.size());
        for (PromptFragment fragment : fragments) {
            if (fragment == null
                    || fragment.priority() == null
                    || fragment.content() == null
                    || fragment.content().isBlank()) {
                continue;
            }
            effective.add(fragment);
        }

        // 稳定排序：同优先级保持传入的相对次序
        effective.sort(Comparator.comparingInt(fragment -> fragment.priority().order()));

        StringBuilder rendered = new StringBuilder();
        for (PromptFragment fragment : effective) {
            if (rendered.length() > 0) {
                rendered.append('\n');
            }
            rendered.append(fragment.content());
        }
        return rendered.toString();
    }
}
