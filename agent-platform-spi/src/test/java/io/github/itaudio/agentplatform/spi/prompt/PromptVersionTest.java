package io.github.itaudio.agentplatform.spi.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 提示词版本的守卫。
 *
 * <p>守的是：摘要稳定且不可还原、版本标识必填。
 */
class PromptVersionTest {

    @Test
    @DisplayName("同一内容得到同一摘要，不同内容得到不同摘要")
    void digestIsStableAndDiscriminating() {
        PromptVersion first = PromptVersion.of("support.v1", "你是客服助手。");
        PromptVersion second = PromptVersion.of("support.v1", "你是客服助手。");
        PromptVersion changed = PromptVersion.of("support.v1", "你是客服助手，只回答退款问题。");

        assertThat(first.digest())
                .as("同一内容必须可比对，否则跨执行无法归因")
                .isEqualTo(second.digest());
        assertThat(changed.digest())
                .as("内容变了摘要必须变")
                .isNotEqualTo(first.digest());
    }

    @Test
    @DisplayName("摘要不可还原出原文")
    void digestDoesNotLeakContent() {
        String secret = "内部策略：退款超过 500 元需经理批准";
        PromptVersion version = PromptVersion.of("policy.v1", secret);

        assertThat(version.digest()).doesNotContain("退款");
        assertThat(version.toString())
                .as("追踪里只放标识与摘要，原文绝不出现")
                .doesNotContain(secret);
    }

    @Test
    @DisplayName("版本标识与摘要必填")
    void requiresIdAndDigest() {
        assertThatThrownBy(() -> new PromptVersion(" ", "abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("版本标识");
        assertThatThrownBy(() -> new PromptVersion("v1", " "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("摘要");
        assertThatThrownBy(() -> PromptVersion.of("v1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("内容");
    }
}
