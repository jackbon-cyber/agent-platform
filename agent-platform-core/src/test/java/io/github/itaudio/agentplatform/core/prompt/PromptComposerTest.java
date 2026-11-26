package io.github.itaudio.agentplatform.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 提示词合成器的行为守护。
 *
 * <p>核心契约：合成结果<b>只</b>取决于输入片段内容与固定优先级顺序，
 * 与片段传入顺序、能力装配顺序、能力注册顺序均无关。
 */
class PromptComposerTest {

    @Test
    void shouldRenderFragmentsInFixedPriorityOrder() {
        PromptComposer composer = new PromptComposer(List.of(
                new PromptFragment(PromptPriority.RAG, "检索结果"),
                new PromptFragment(PromptPriority.WORKING_MEMORY, "工作记忆"),
                new PromptFragment(PromptPriority.LONG_TERM_MEMORY, "长期记忆"),
                new PromptFragment(PromptPriority.SKILL, "技能清单")));

        String rendered = composer.render();

        assertThat(rendered).isEqualTo("技能清单\n工作记忆\n长期记忆\n检索结果");
    }

    @Test
    void shouldProduceIdenticalOutputWhenInputOrderIsShuffled() {
        List<PromptFragment> canonical = List.of(
                new PromptFragment(PromptPriority.BASE, "基础"),
                new PromptFragment(PromptPriority.IDENTITY, "身份"),
                new PromptFragment(PromptPriority.SKILL, "技能"),
                new PromptFragment(PromptPriority.SUBAGENT, "子智能体"),
                new PromptFragment(PromptPriority.WORKING_MEMORY, "工作记忆"),
                new PromptFragment(PromptPriority.LONG_TERM_MEMORY, "长期记忆"),
                new PromptFragment(PromptPriority.RAG, "检索"),
                new PromptFragment(PromptPriority.CURRENT_TASK, "任务"));

        String expected = new PromptComposer(canonical).render();

        List<PromptFragment> shuffled = new ArrayList<>(canonical);
        Collections.reverse(shuffled);

        assertThat(new PromptComposer(shuffled).render()).isEqualTo(expected);
    }

    @Test
    void subAgentPrioritySitsBetweenSkillAndWorkingMemory() {
        // 子智能体清单回答「有哪些协作者可用」，必须在工作记忆之前 ——
        // 模型要先知道有谁可派，才谈得上把任务上下文交给协作者。
        assertThat(PromptPriority.SUBAGENT.order())
                .isGreaterThan(PromptPriority.SKILL.order())
                .isLessThan(PromptPriority.WORKING_MEMORY.order());
    }

    @Test
    void subAgentManifestIsRenderedBeforeWorkingMemory() {
        String rendered = new PromptComposer(List.of(
                new PromptFragment(PromptPriority.WORKING_MEMORY, "工作记忆"),
                new PromptFragment(PromptPriority.SUBAGENT, "子智能体清单"))).render();

        assertThat(rendered).isEqualTo("子智能体清单\n工作记忆");
    }

    @Test
    void shouldSkipBlankFragmentsWithoutLeavingBlankLines() {
        PromptComposer composer = new PromptComposer(List.of(
                new PromptFragment(PromptPriority.BASE, "基础"),
                new PromptFragment(PromptPriority.SKILL, ""),
                new PromptFragment(PromptPriority.RAG, "   "),
                new PromptFragment(PromptPriority.CURRENT_TASK, "任务")));

        String rendered = composer.render();

        assertThat(rendered).isEqualTo("基础\n任务");
        assertThat(rendered).doesNotContain("\n\n");
    }

    @Test
    void shouldKeepRelativeOrderOfSamePriorityFragments() {
        PromptComposer composer = new PromptComposer(List.of(
                new PromptFragment(PromptPriority.SKILL, "技能一"),
                new PromptFragment(PromptPriority.SKILL, "技能二"),
                new PromptFragment(PromptPriority.SKILL, "技能三")));

        assertThat(composer.render()).isEqualTo("技能一\n技能二\n技能三");
    }

    @Test
    void shouldRenderEmptyStringWhenNoFragments() {
        assertThat(new PromptComposer(List.of()).render()).isEmpty();
    }

    @Test
    void shouldRenderBasePriorityBeforeHigherPriorities() {
        PromptComposer composer = new PromptComposer(List.of(
                new PromptFragment(PromptPriority.CURRENT_TASK, "任务"),
                new PromptFragment(PromptPriority.BASE, "基础")));

        assertThat(composer.render()).isEqualTo("基础\n任务");
    }
}
