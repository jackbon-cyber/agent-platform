package io.github.itaudio.agentplatform.core.registry;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.prompt.PromptComposer;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 提示词片段的确定性装配 —— §10.4 反目标二在 core 层的守护。
 *
 * <p><b>被守护的契约</b>：
 * 提示词合成结果<b>只</b>取决于片段内容与固定优先级，
 * <b>与能力的注册顺序、装配顺序无关</b>。
 *
 * <p><b>为什么这条契约需要一个专门的守护</b>：
 * 片段的收集域（{@code AssemblyFragments}）决定「片段以什么顺序进入合成器」。
 * 若它按到达顺序收集，同优先级的多段内容就会随注册顺序漂移：
 * 同一份定义在两次部署（注册顺序不同）里产出不同的系统提示词。
 * 这类缺陷不会让任何单条既有测试变红 ——
 * 只有「换注册顺序再比一次」才看得出来。
 *
 * <p><b>为什么挑这两对能力做样本</b>：
 * 工作记忆（{@code memory.working}）与情景记忆（{@code memory.episodic}）
 * 都贡献 {@code WORKING_MEMORY}（400）优先级的片段 ——
 * 它们是真实能力里唯一会「同优先级相遇」的一对。
 */
class PromptFragmentDeterminismTest {

    @Test
    @DisplayName("改变能力的注册顺序不改变提示词片段的顺序")
    void changingCapabilityRegistrationOrderDoesNotChangeFragmentOrder() {
        List<String> forward = List.of("memory.working", "memory.episodic");
        List<String> swapped = List.of("memory.episodic", "memory.working");

        List<String> first = assembleFragments(forward);
        List<String> second = assembleFragments(swapped);

        assertThat(second)
                .as("同优先级片段的相对次序必须与注册顺序无关")
                .isEqualTo(first);
    }

    @Test
    @DisplayName("改变能力的注册顺序不改变最终合成的系统提示词")
    void changingCapabilityRegistrationOrderDoesNotChangeTheRenderedPrompt() {
        List<String> forward = List.of("memory.working", "memory.episodic");
        List<String> swapped = List.of("memory.episodic", "memory.working");

        String first = render(assembleFragments(forward));
        String second = render(assembleFragments(swapped));

        assertThat(second)
                .as("最终系统提示词必须与注册顺序无关")
                .isEqualTo(first);
    }

    @Test
    @DisplayName("同一份定义重复装配产出逐字相同的片段集合")
    void repeatedAssemblyProducesIdenticalFragments() {
        List<String> registrationOrder = List.of("memory.working", "memory.episodic");

        List<String> first = assembleFragments(registrationOrder);
        List<String> second = assembleFragments(registrationOrder);

        assertThat(second)
                .as("同一份定义重复装配必须产出逐字相同的片段集合")
                .isEqualTo(first);
    }

    @Test
    @DisplayName("同一能力贡献的多段同优先级片段保持其贡献先后次序")
    void sameCapabilityKeepsItsOwnContributionOrder() {
        DefaultCapabilityRegistry registry = newRegistry();
        registry.register(new MultiFragmentCapability("memory.working"));

        CapabilityAssembly assembly = registry.assemble(
                spec("memory.working"), TestContexts.root(spec("memory.working")));

        assertThat(assembly.promptFragments())
                .extracting(PromptFragment::content)
                .containsSubsequence("第一段", "第二段");
    }

    /**
     * 以指定的能力注册顺序装配，返回片段内容列表。
     *
     * @param registrationOrder 能力注册顺序
     * @return 片段内容列表
     */
    private static List<String> assembleFragments(List<String> registrationOrder) {
        DefaultCapabilityRegistry registry = newRegistry();
        for (String capabilityId : registrationOrder) {
            registry.register(new SamePriorityCapability(capabilityId));
        }
        AgentSpec spec = spec(registrationOrder.toArray(new String[0]));
        CapabilityAssembly assembly = registry.assemble(spec, TestContexts.root(spec));
        return assembly.promptFragments().stream().map(PromptFragment::content).toList();
    }

    /**
     * 渲染提示词。
     *
     * @param fragments 片段内容列表
     * @return 渲染结果
     */
    private static String render(List<String> fragments) {
        List<PromptFragment> wrapped = fragments.stream()
                .map(content -> new PromptFragment(PromptPriority.WORKING_MEMORY, content))
                .toList();
        return new PromptComposer(wrapped).render();
    }

    /**
     * 构造注册表 —— 复用 {@code CapabilityRegistryTest} 的纯 SPI 构建器替身。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry newRegistry() {
        return new DefaultCapabilityRegistry(CapabilityRegistryTest.RecordingBuilder::new);
    }

    /**
     * 构造只声明指定能力的定义。
     *
     * @param capabilityIds 能力标识
     * @return 定义
     */
    private static AgentSpec spec(String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String capabilityId : capabilityIds) {
            capabilities.add(new CapabilitySpec(capabilityId, Map.of()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("determinism-agent", "1.0.0", "确定性验证", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 贡献同一优先级片段的能力 —— 全部落在 {@code WORKING_MEMORY}（400）。
     */
    private static final class SamePriorityCapability implements AgentCapability {

        /** 能力标识。 */
        private final String capabilityId;

        /**
         * 构造能力。
         *
         * @param capabilityId 能力标识
         */
        SamePriorityCapability(String capabilityId) {
            this.capabilityId = capabilityId;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 本能力不做配置校验。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            context.contributePrompt(PromptPriority.WORKING_MEMORY, "片段-" + capabilityId);
        }
    }

    /**
     * 贡献多段同优先级片段的能力 —— 用于验证能力内部的贡献次序得以保留。
     */
    private static final class MultiFragmentCapability implements AgentCapability {

        /** 能力标识。 */
        private final String capabilityId;

        /**
         * 构造能力。
         *
         * @param capabilityId 能力标识
         */
        MultiFragmentCapability(String capabilityId) {
            this.capabilityId = capabilityId;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 本能力不做配置校验。
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            context.contributePrompt(PromptPriority.WORKING_MEMORY, "第一段");
            context.contributePrompt(PromptPriority.WORKING_MEMORY, "第二段");
        }
    }
}
