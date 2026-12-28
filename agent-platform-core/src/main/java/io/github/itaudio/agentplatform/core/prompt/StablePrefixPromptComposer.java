package io.github.itaudio.agentplatform.core.prompt;

import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 稳定前缀提示词合成器 —— 在 {@link PromptComposer} 之上增加段级指纹与固定段顺序。
 *
 * <p><b>为什么区分稳定段与易变段</b>：Prompt Cache 只在完全相同的前缀上命中。
 * 系统提示词、工具目录、环境信息跨 Turn 不变，必须排在前面且不夹带当前时间；
 * 对话历史与当前时间只追加在尾部，否则一次时间变化就让整段前缀失效。
 *
 * <p><b>段哈希用于归因</b>：缓存未命中先比较段哈希，
 * 判断到底是哪个固定段发生变化，而不是把「缓存失效」笼统当成模型波动 ——
 * 这把「缓存未命中当 Bug 排查」变成可执行的诊断事实。
 *
 * <p><b>只扩展不替换</b>：本类组合既有 {@link PromptComposer}，
 * 固定优先级排序与空白片段跳过的契约完全沿用。
 */
public final class StablePrefixPromptComposer {

    /** 不参与稳定前缀的优先级 —— 易变信息只能落在这里。 */
    private static final PromptPriority VOLATILE_PRIORITY = PromptPriority.CURRENT_TASK;

    /** 底层合成器。 */
    private final PromptComposer composer;

    /**
     * 构造稳定前缀合成器。
     *
     * @param fragments 提示词片段；缺省时视为空列表
     */
    public StablePrefixPromptComposer(List<PromptFragment> fragments) {
        this.composer = new PromptComposer(fragments);
    }

    /**
     * 渲染完整系统提示词 —— 稳定段在前，易变段在尾。
     *
     * @return 合成后的提示词文本
     */
    public String render() {
        return composer.render();
    }

    /**
     * 返回稳定前缀 —— 只含跨 Turn 不变的固定段。
     *
     * @return 稳定前缀文本；无稳定段时为空串
     */
    public String stablePrefix() {
        return renderSegments(stableFragments());
    }

    /**
     * 返回稳定前缀的摘要 —— 可直接作为 Prompt Cache 前缀指纹与提示词版本归因。
     *
     * @return 前缀摘要；无稳定段时为 {@code null}
     */
    public String prefixDigest() {
        String prefix = stablePrefix();
        return prefix.isEmpty() ? null : io.github.itaudio.agentplatform.spi.prompt.PromptVersion
                .digestOf(prefix);
    }

    /**
     * 返回各段的稳定摘要 —— 按合成顺序排列，用于定位是哪一段破坏了缓存。
     *
     * <p>键为 {@code PRIORITY#序号}（同优先级多段追加 {@code -序号}），
     * 值为该段内容的 SHA-256 前 16 位；空白片段不产生条目。
     *
     * @return 段摘要映射，保持合成顺序
     */
    public Map<String, String> segmentDigests() {
        List<PromptFragment> effective = effectiveFragments();
        Map<String, String> digests = new LinkedHashMap<>();
        Map<PromptPriority, Integer> counters = new LinkedHashMap<>();
        for (PromptFragment fragment : effective) {
            int index = counters.merge(fragment.priority(), 1, Integer::sum);
            String key = fragment.priority().name() + "#" + index;
            digests.put(key, io.github.itaudio.agentplatform.spi.prompt.PromptVersion
                    .digestOf(fragment.content()));
        }
        return Map.copyOf(digests);
    }

    /**
     * 逐段比较稳定前缀的摘要，定位发生变化的具体段。
     *
     * <p>缓存未命中时，据此回答「是谁改了前缀」，而不是靠猜测；
     * 易变尾段（当前时间 / 本轮任务）不参与此比较。
     *
     * @param other 另一次合成的段摘要
     * @return 稳定前缀中发生新增、删除或内容变化的段键列表（保持当前段顺序）
     */
    public List<String> changedStableSegments(Map<String, String> other) {
        return changedSegments(other, true);
    }

    /**
     * 逐段比较两次合成的摘要，定位发生变化的具体段。
     *
     * @param other 另一次合成的段摘要
     * @return 发生新增、删除或内容变化的段键列表（保持当前段顺序）
     */
    public List<String> changedSegments(Map<String, String> other) {
        return changedSegments(other, false);
    }

    /**
     * 按稳定段过滤比较段摘要。
     *
     * @param other      另一次合成的段摘要
     * @param stableOnly 是否只比较稳定段
     * @return 变化段键列表
     */
    private List<String> changedSegments(Map<String, String> other, boolean stableOnly) {
        Map<String, String> current = segmentDigests();
        Map<String, String> baseline = other == null ? Map.of() : other;
        List<String> changed = new ArrayList<>();
        for (String key : current.keySet()) {
            if (stableOnly && key.startsWith(VOLATILE_PRIORITY.name() + "#")) {
                continue;
            }
            if (!current.get(key).equals(baseline.get(key))) {
                changed.add(key);
            }
        }
        for (String key : baseline.keySet()) {
            if (!current.containsKey(key)
                    && !(stableOnly && key.startsWith(VOLATILE_PRIORITY.name() + "#"))) {
                changed.add(key);
            }
        }
        return List.copyOf(changed);
    }

    /**
     * 返回已过滤并按固定优先级稳定排序的片段。
     *
     * @return 有效片段列表
     */
    private List<PromptFragment> effectiveFragments() {
        // 复用合成器的过滤与稳定排序语义：通过 render 无法取回片段，
        // 因此这里按同一契约重放过滤与排序，顺序与 PromptComposer 完全一致。
        List<PromptFragment> effective = new ArrayList<>();
        for (PromptFragment fragment : composer.fragments()) {
            if (fragment == null
                    || fragment.priority() == null
                    || fragment.content() == null
                    || fragment.content().isBlank()) {
                continue;
            }
            effective.add(fragment);
        }
        effective.sort(java.util.Comparator.comparingInt(f -> f.priority().order()));
        return effective;
    }

    /**
     * 返回参与稳定前缀的片段。
     *
     * @return 稳定段列表
     */
    private List<PromptFragment> stableFragments() {
        return effectiveFragments().stream()
                .filter(fragment -> fragment.priority().order() < VOLATILE_PRIORITY.order())
                .toList();
    }

    /**
     * 渲染指定片段列表。
     *
     * @param segments 片段列表
     * @return 渲染文本
     */
    private static String renderSegments(List<PromptFragment> segments) {
        StringBuilder rendered = new StringBuilder();
        for (PromptFragment fragment : segments) {
            if (rendered.length() > 0) {
                rendered.append('\n');
            }
            rendered.append(fragment.content());
        }
        return rendered.toString();
    }
}
