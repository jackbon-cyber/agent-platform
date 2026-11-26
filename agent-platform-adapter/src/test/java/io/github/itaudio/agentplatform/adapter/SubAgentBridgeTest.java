package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 子智能体桥接的行为守护 —— 平台契约到框架声明的翻译。
 *
 * <p><b>为什么在 adapter 层守护</b>：翻译的正确性只有对着<b>框架的真实类型</b>
 * 才能断言。core 层看不到框架类型（那正是隔离层的目的），
 * 因此逐项对应关系的守护必须落在 adapter 内。
 *
 * <p><b>守护的边界</b>：本测试断言「平台声明的语义被如实翻译」，
 * 不断言框架自身的子智能体行为 —— 那由框架自身守护。
 */
class SubAgentBridgeTest {

    @Test
    @DisplayName("平台声明的每个字段都必须被翻译到框架声明")
    void everyPlatformFieldIsTranslated() {
        SubAgentDeclaration platform = new SubAgentDeclaration(
                "researcher",
                "负责深度检索与事实核查",
                "researcher@1.0.0",
                List.of("rag.generic"),
                List.of("knowledge-search"),
                true,
                7,
                true);

        io.agentscope.harness.agent.subagent.SubagentDeclaration translated =
                SubAgentBridge.translate(platform);

        assertThat(translated.getName()).isEqualTo("researcher");
        assertThat(translated.getDescription()).isEqualTo("负责深度检索与事实核查");
        assertThat(translated.getTools()).containsExactly("knowledge-search");
        assertThat(translated.getExposeToUser()).isTrue();
        assertThat(translated.getMaxIters()).isEqualTo(7);
        assertThat(translated.isInheritParentPermissions()).isTrue();
    }

    @Test
    @DisplayName("翻译后的声明必须标记为子智能体 —— 不是主智能体")
    void translatedDeclarationIsMarkedAsSubagent() {
        io.agentscope.harness.agent.subagent.SubagentDeclaration translated =
                SubAgentBridge.translate(SubAgentDeclaration.of("a", "职责", "a@1.0.0"));

        assertThat(translated.getMode())
                .isEqualTo(io.agentscope.harness.agent.subagent.SubagentDeclaration.Mode.SUBAGENT);
    }

    @Test
    @DisplayName("默认声明不可见、迭代上限沿用框架缺省值（平台不另设一套）")
    void defaultVisibilityAndIterationLimitAreLeftToTheFramework() {
        io.agentscope.harness.agent.subagent.SubagentDeclaration translated =
                SubAgentBridge.translate(SubAgentDeclaration.of("a", "职责", "a@1.0.0"));

        assertThat(translated.getExposeToUser()).isNull();
        // 平台未指定迭代上限时，框架用自己的缺省值（10）——
        // 平台不另设一套缺省，避免「平台缺省」与「框架缺省」两套语义。
        assertThat(translated.getMaxIters()).isEqualTo(10);
    }

    @Test
    @DisplayName("清单翻译必须保持声明顺序")
    void translationPreservesOrder() {
        List<io.agentscope.harness.agent.subagent.SubagentDeclaration> translated =
                SubAgentBridge.translateAll(List.of(
                        SubAgentDeclaration.of("a", "职责", "a@1.0.0"),
                        SubAgentDeclaration.of("b", "职责", "b@1.0.0"),
                        SubAgentDeclaration.of("c", "职责", "c@1.0.0")));

        assertThat(translated).extracting(
                        io.agentscope.harness.agent.subagent.SubagentDeclaration::getName)
                .containsExactly("a", "b", "c");
    }

    @Test
    @DisplayName("空清单翻译为空清单 —— 不产生任何声明")
    void emptyListTranslatesToEmptyList() {
        assertThat(SubAgentBridge.translateAll(List.of())).isEmpty();
        assertThat(SubAgentBridge.translateAll(null)).isEmpty();
    }
}
