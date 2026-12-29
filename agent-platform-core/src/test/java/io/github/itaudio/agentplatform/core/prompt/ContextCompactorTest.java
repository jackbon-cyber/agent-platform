package io.github.itaudio.agentplatform.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.CompactionSpec;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 上下文压缩器测试 —— P2-1 Token 预算触发与用户可见消息保留。
 */
class ContextCompactorTest {

    @Test
    @DisplayName("happy path：Token 预算达到 100k 触发压缩，保留尾部与最近用户可见消息")
    void tokenBudgetTriggersCompactionAndKeepsUserVisibleMessages() {
        ContextCompactor compactor = new ContextCompactor();
        List<String> messages = List.of(
                "旧消息-1", "用户可见-1", "旧消息-2", "工具长输出", "用户可见-2", "尾部-1");
        CompactionSpec spec = new CompactionSpec(40, 2, 100_000, 2);

        ContextCompactor.CompactionResult result = compactor.evaluate(
                spec, messages, text -> 50_000, Set.of(1, 4));

        assertThat(result.compacted()).isTrue();
        assertThat(result.estimatedTokens()).isEqualTo(300_000);
        assertThat(result.preservedMessages()).containsExactly("用户可见-1");
        assertThat(result.tailMessages()).containsExactly("用户可见-2", "尾部-1");
        assertThat(result.summaryPrompt()).contains("旧消息-1").contains("旧消息-2").contains("工具长输出")
                .doesNotContain("用户可见-1").doesNotContain("用户可见-2");
        assertThat(result.compactedContext("摘要内容"))
                .containsExactly("[历史摘要] 摘要内容", "用户可见-1",
                        "用户可见-2", "尾部-1");
    }

    @Test
    @DisplayName("failure path：未到预算不压缩；旧的消息条数阈值仍生效")
    void legacyMessageThresholdStillWorksAndBelowBudgetDoesNotCompact() {
        ContextCompactor compactor = new ContextCompactor();
        List<String> messages = List.of("a", "b", "c");

        assertThat(compactor.evaluate(
                new CompactionSpec(40, 2, 100_000, 2), messages, text -> 100, Set.of())
                .compacted()).isFalse();
        assertThat(compactor.evaluate(
                new CompactionSpec(3, 1), messages, text -> 1, Set.of())
                .compacted()).isTrue();
    }
}
