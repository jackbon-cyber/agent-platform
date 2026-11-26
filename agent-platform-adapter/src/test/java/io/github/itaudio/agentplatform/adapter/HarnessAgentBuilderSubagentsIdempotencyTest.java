package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import java.lang.reflect.Field;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 子智能体登记的幂等性守护 —— 平台侧的「重复登记不产生重复」。
 *
 * <p><b>为什么需要这份测试</b>：框架的
 * {@code io.agentscope.harness.agent.HarnessAgent.Builder#subagents(...)}
 * 是<b>追加</b>语义（{@code List.addAll}）—— 它不做任何去重。
 * 幂等因此完全是<b>平台侧</b>的责任：平台必须在调用框架之前判重，
 * 否则同一份清单登记两次就会在框架侧产生两份重复的子智能体登记。
 *
 * <p><b>为什么断言框架侧的规模</b>：只断言平台侧的观察投影是不够的 ——
 * 平台侧可以「只记一次」而照样把重复清单追加给框架。
 * 因此测试同时反射读取框架构建器里的 {@code subagentDeclarations}，
 * 断言两侧的规模始终一致。
 *
 * <p><b>为什么用同一个构建器实例</b>：幂等问题是「同一个构建器上重复调用」
 * 才暴露的 —— 每次用新构建器（现有测试的形态）永远测不到这条路径。
 */
class HarnessAgentBuilderSubagentsIdempotencyTest {

    /** 框架构建器里存放子智能体声明的字段名。 */
    private static final String FRAMEWORK_SUBAGENT_FIELD = "subagentDeclarations";

    /** 平台构建器里持有框架构建器的字段名。 */
    private static final String PLATFORM_FRAMEWORK_BUILDER_FIELD = "frameworkBuilder";

    /** 登记两份不同清单后期望的子智能体数量。 */
    private static final int EXPECTED_TWO_DECLARATIONS = 2;

    @Test
    @DisplayName("同一个构建器上重复登记同一份清单 —— 平台侧与框架侧都不变化")
    void repeatedIdenticalRegistrationChangesNothing() throws Exception {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        List<SubAgentDeclaration> declarations = List.of(
                SubAgentDeclaration.of("researcher", "负责深度检索", "researcher@1.0.0"),
                SubAgentDeclaration.of("writer", "负责撰写报告", "writer@1.0.0"));

        builder.subagents(declarations);
        int platformSizeAfterFirst = builder.declaredSubAgents().size();
        int frameworkSizeAfterFirst = frameworkDeclarationCount(builder);

        builder.subagents(declarations);

        assertThat(builder.declaredSubAgents())
                .as("重复登记同一份清单不得使平台侧登记规模变化")
                .hasSize(platformSizeAfterFirst);
        assertThat(frameworkDeclarationCount(builder))
                .as("重复登记同一份清单不得使框架侧产生重复的子智能体登记")
                .isEqualTo(frameworkSizeAfterFirst);
    }

    @Test
    @DisplayName("同一个构建器上登记不同清单 —— 平台侧累积，框架侧追加")
    void differentRegistrationsAccumulate() throws Exception {
        HarnessAgentBuilder builder = new HarnessAgentBuilder();
        SubAgentDeclaration first = SubAgentDeclaration.of("researcher", "负责深度检索", "researcher@1.0.0");
        SubAgentDeclaration second = SubAgentDeclaration.of("writer", "负责撰写报告", "writer@1.0.0");

        builder.subagents(List.of(first));
        builder.subagents(List.of(second));

        assertThat(builder.declaredSubAgents())
                .as("平台侧的观察投影必须是累积后的完整清单")
                .containsExactly(first, second);
        assertThat(frameworkDeclarationCount(builder))
                .as("框架侧按追加语义累积登记")
                .isEqualTo(EXPECTED_TWO_DECLARATIONS);
    }

    /**
     * 读取框架构建器里实际登记的子智能体声明数量。
     *
     * <p><b>为什么走反射</b>：框架构建器的 {@code subagentDeclarations} 字段是
     * 包级可见且不可访问的 —— 平台侧没有合法的公开读入口，
     * 而「框架侧到底登记了几条」正是本测试必须断言的事实。
     *
     * @param builder 平台构建器
     * @return 框架侧已登记的子智能体声明数量
     * @throws ReflectiveOperationException 反射读取失败时抛出
     */
    private static int frameworkDeclarationCount(HarnessAgentBuilder builder)
            throws ReflectiveOperationException {
        Field frameworkBuilderField =
                HarnessAgentBuilder.class.getDeclaredField(PLATFORM_FRAMEWORK_BUILDER_FIELD);
        frameworkBuilderField.setAccessible(true);
        Object frameworkBuilder = frameworkBuilderField.get(builder);

        Field declarationsField =
                frameworkBuilder.getClass().getDeclaredField(FRAMEWORK_SUBAGENT_FIELD);
        declarationsField.setAccessible(true);
        Object declarations = declarationsField.get(frameworkBuilder);

        return ((List<?>) declarations).size();
    }
}
