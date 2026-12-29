package io.github.itaudio.agentplatform.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 稳定前缀提示词合成器的单元测试 —— P2-1 Prompt Cache 前缀契约。
 */
class StablePrefixPromptComposerTest {

    @Test
    @DisplayName("happy path：易变段只影响尾段，稳定前缀与段哈希保持不变")
    void volatileTaskDoesNotInvalidateStablePrefix() {
        List<PromptFragment> stable = List.of(
                new PromptFragment(PromptPriority.BASE, "系统提示词"),
                new PromptFragment(PromptPriority.SKILL, "工具目录"),
                new PromptFragment(PromptPriority.IDENTITY, "环境信息"));
        StablePrefixPromptComposer first = new StablePrefixPromptComposer(
                concat(stable, new PromptFragment(PromptPriority.CURRENT_TASK, "2026-12-28 09:30 任务 A")));
        StablePrefixPromptComposer second = new StablePrefixPromptComposer(
                concat(stable, new PromptFragment(PromptPriority.CURRENT_TASK, "2026-12-28 09:31 任务 B")));

        assertThat(first.stablePrefix()).isEqualTo("系统提示词\n环境信息\n工具目录");
        assertThat(second.stablePrefix()).isEqualTo(first.stablePrefix());
        assertThat(second.prefixDigest()).isEqualTo(first.prefixDigest());
        assertThat(second.render()).isNotEqualTo(first.render());
        assertThat(second.changedSegments(first.segmentDigests()))
                .as("CURRENT_TASK 是易变尾段，不应计入稳定前缀变化")
                .containsOnly("CURRENT_TASK#1");
        assertThat(second.changedStableSegments(first.segmentDigests())).isEmpty();
    }

    @Test
    @DisplayName("failure path：固定段内容变化可定位到具体段，缓存未命中不再是黑盒")
    void changedStableSegmentIsIdentified() {
        StablePrefixPromptComposer baseline = new StablePrefixPromptComposer(List.of(
                new PromptFragment(PromptPriority.BASE, "系统提示词"),
                new PromptFragment(PromptPriority.SKILL, "工具目录"),
                new PromptFragment(PromptPriority.CURRENT_TASK, "任务")));
        StablePrefixPromptComposer changed = new StablePrefixPromptComposer(List.of(
                new PromptFragment(PromptPriority.BASE, "系统提示词"),
                new PromptFragment(PromptPriority.SKILL, "工具目录 v2"),
                new PromptFragment(PromptPriority.CURRENT_TASK, "任务")));

        assertThat(changed.prefixDigest()).isNotEqualTo(baseline.prefixDigest());
        assertThat(changed.changedSegments(baseline.segmentDigests()))
                .containsExactly("SKILL#1");
    }

    private static List<PromptFragment> concat(List<PromptFragment> base, PromptFragment extra) {
        java.util.List<PromptFragment> combined = new java.util.ArrayList<>(base);
        combined.add(extra);
        return combined;
    }
}
