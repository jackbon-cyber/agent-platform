package io.github.itaudio.agentplatform.adapter.orchestration.skill;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.orchestration.SkillArgumentBinding;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionPort;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SkillExecutionResult;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 内存技能执行器的实现专属测试 —— 覆盖契约套件管不到的语义。
 *
 * <p><b>为什么这些断言不在契约套件里</b>：
 * 「参数绑定怎么判定」「技能正文怎么渲染」
 * 是<b>这一种实现</b>的具体语义，
 * 不是所有实现都必须以同样方式做到的。
 */
class InMemorySkillExecutionAdapterTest {

    /** 测试使用的技能复合标识。 */
    private static final String SKILL_ID = "contract-source:contract-skill";

    /** 测试使用的超时。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /**
     * 产出一条带技能目录的执行器。
     *
     * @param requiredArguments 技能所需参数名清单
     * @return 执行器
     */
    private static InMemorySkillExecutionAdapter executorWith(
            List<String> requiredArguments) {
        Map<String, SkillDescriptor> catalog = Map.of(
                SKILL_ID,
                new SkillDescriptor(
                        "contract-skill",
                        "contract-skill",
                        "契约测试技能描述",
                        "技能正文",
                        "contract-source"));
        return new InMemorySkillExecutionAdapter(catalog, Map.of(SKILL_ID, requiredArguments));
    }

    @Test
    @DisplayName("参数齐备时绑定结果完整")
    void bindingIsCompleteWhenAllArgumentsArePresent() {
        SkillArgumentBinding binding = executorWith(List.of("city", "day"))
                .bindArguments(SKILL_ID, Map.of("city", "北京", "day", "周一"));

        assertThat(binding.isComplete()).isTrue();
        assertThat(binding.boundArguments()).containsExactlyInAnyOrder("city", "day");
        assertThat(binding.missingArguments()).isEmpty();
    }

    @Test
    @DisplayName("参数不全时缺失清单如实列出")
    void bindingReportsMissingArguments() {
        SkillArgumentBinding binding = executorWith(List.of("city", "day"))
                .bindArguments(SKILL_ID, Map.of("city", "北京"));

        assertThat(binding.isComplete()).isFalse();
        assertThat(binding.boundArguments()).containsExactly("city");
        assertThat(binding.missingArguments()).containsExactly("day");
    }

    @Test
    @DisplayName("技能不存在时抛出可定位的异常")
    void unknownSkillYieldsLocatableException() {
        SkillExecutionPort executor = executorWith(List.of());

        assertThatThrownBy(() -> executor.resolve("不存在的技能"))
                .as("技能不存在必须抛出契约自有的异常类型")
                .isInstanceOf(SkillExecutionPort.SkillExecutionException.class)
                .hasMessageContaining("不存在的技能");
    }

    @Test
    @DisplayName("参数缺失时执行被拒绝，且错误指明缺了什么")
    void missingArgumentsPreventExecutionWithLocatableError() {
        SkillExecutionPort executor = executorWith(List.of("city", "day"));

        assertThatThrownBy(() -> executor.execute(
                        new SkillExecutionRequest(SKILL_ID, Map.of("city", "北京"), TIMEOUT)))
                .as("参数缺失时必须拒绝执行")
                .isInstanceOf(SkillExecutionPort.SkillExecutionException.class)
                .hasMessageContaining("day");
    }

    @Test
    @DisplayName("执行结果渲染技能正文与调用参数")
    void executionRendersContentAndArguments() {
        SkillExecutionPort executor = executorWith(List.of("city"));

        SkillExecutionResult result = executor.execute(
                new SkillExecutionRequest(SKILL_ID, Map.of("city", "北京"), TIMEOUT));

        assertThat(result.timedOut()).isFalse();
        assertThat(result.output())
                .as("执行结果必须包含技能正文")
                .contains("技能正文");
        assertThat(result.output())
                .as("执行结果必须包含调用参数")
                .contains("city=北京");
    }
}
