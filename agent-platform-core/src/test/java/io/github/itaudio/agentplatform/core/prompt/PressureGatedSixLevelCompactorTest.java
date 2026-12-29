package io.github.itaudio.agentplatform.core.prompt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 压力门控六级压缩引擎测试。
 *
 * <p>验收点：压力低于阈值不压缩、逐级达标停止、当前轮次永不触碰、
 * 无摘要器不伪造摘要、六级后仍超限显式失败。
 */
class PressureGatedSixLevelCompactorTest {

    /** 长文本工厂：生成指定长度的内容。 */
    private static String longText(String seed, int length) {
        return (seed + " ").repeat(length / (seed.length() + 1) + 1).substring(0, length);
    }

    @Test
    @DisplayName("happy path：低压不压缩，级别为 0 且原样返回")
    void belowPressureDoesNothing() {
        PressureGatedSixLevelCompactor compactor =
                new PressureGatedSixLevelCompactor(10_000, null);
        List<CompactionMessage> messages = List.of(
                new CompactionMessage(CompactionRole.USER, "你好"),
                new CompactionMessage(CompactionRole.ASSISTANT, "已收到"));

        SixLevelCompactionResult result = compactor.compress(messages, 1);

        assertThat(result.levelApplied()).isZero();
        assertThat(result.messages()).containsExactlyElementsOf(messages);
    }

    @Test
    @DisplayName("逐级达标停止：工具长输出在第 1 级省略后达标，当前轮次原样保留")
    void levelOneElisionSufficesAndProtectsCurrentRound() {
        PressureGatedSixLevelCompactor compactor =
                new PressureGatedSixLevelCompactor(200, null);
        String toolBody = longText("tool-output", 4000);
        List<CompactionMessage> messages = List.of(
                new CompactionMessage(CompactionRole.TOOL, toolBody),
                new CompactionMessage(CompactionRole.USER, "当前问题"),
                new CompactionMessage(CompactionRole.ASSISTANT, "当前回答草稿"));

        SixLevelCompactionResult result = compactor.compress(messages, 1);

        assertThat(result.levelApplied()).isEqualTo(1);
        assertThat(result.tokensAfter()).isLessThanOrEqualTo(200);
        assertThat(result.messages()).hasSize(3);
        assertThat(result.messages().get(2).text()).isEqualTo("当前回答草稿");
        assertThat(result.messages().get(0).text()).contains("省略").hasSizeLessThan(toolBody.length());
    }

    @Test
    @DisplayName("摘要器把历史轮次折叠为摘要消息，不伪造摘要")
    void summarizerCollapsesHistoryWithoutFabrication() {
        PressureGatedSixLevelCompactor compactor = new PressureGatedSixLevelCompactor(
                300, history -> "摘要：已处理订单异常并定位超时关闭规则");
        List<CompactionMessage> messages = List.of(
                new CompactionMessage(CompactionRole.USER, longText("user-history", 2000)),
                new CompactionMessage(CompactionRole.ASSISTANT, longText("assistant-history", 2000)),
                new CompactionMessage(CompactionRole.USER, "当前追问"));

        SixLevelCompactionResult result = compactor.compress(messages, 2);

        assertThat(result.levelApplied()).isBetween(2, 6);
        assertThat(result.messages()).anyMatch(m -> m.role() == CompactionRole.SUMMARY
                && m.text().contains("订单异常"));
        assertThat(result.messages().get(result.messages().size() - 1).text()).isEqualTo("当前追问");
    }

    @Test
    @DisplayName("failure path：六级后仍超限显式失败，当前轮次不被悄悄丢弃")
    void stillOverTargetAfterLevelSixFailsExplicitly() {
        PressureGatedSixLevelCompactor compactor =
                new PressureGatedSixLevelCompactor(50, null);
        List<CompactionMessage> messages = List.of(
                new CompactionMessage(CompactionRole.USER, longText("history", 4000)),
                new CompactionMessage(CompactionRole.ASSISTANT, longText("history", 4000)),
                new CompactionMessage(CompactionRole.USER, longText("current-round", 4000)));

        assertThatThrownBy(() -> compactor.compress(messages, 2))
                .isInstanceOf(CompactionFailedException.class)
                .hasMessageContaining("level 6");
    }
}
