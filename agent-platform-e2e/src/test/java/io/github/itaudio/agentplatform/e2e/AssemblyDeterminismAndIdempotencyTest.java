package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.prompt.PromptComposer;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.RuntimeCapabilityContext;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * §10.4 反目标二 —— 幂等性与确定性。
 *
 * <p><b>两项验收</b>：
 * <ol>
 *   <li><b>同一份定义重复装配结果一致</b> —— 装配两次，产出的
 *       提示词片段集合与最终系统提示词<b>逐字相同</b>；</li>
 *   <li><b>改变能力注册顺序不改变提示词合成结果</b> ——
 *       同一份定义，以不同的<b>能力注册顺序</b>装配两次，
 *       产出的提示词合成结果与装配结果<b>逐字相同</b>。</li>
 * </ol>
 *
 * <p><b>为什么第 2 项曾经是真缺陷</b>：
 * {@code PromptComposer} 的契约写明「合成结果 SHALL NOT 受能力的
 * 装配顺序或注册顺序影响」，但它只按优先级做<b>稳定排序</b> ——
 * 同优先级的片段保持<b>到达顺序</b>。
 * 而 {@code memory.working} 与 {@code memory.episodic} 都贡献
 * {@code WORKING_MEMORY}（400）优先级的片段，
 * 于是它们的相对次序会随<b>注册顺序</b>漂移：
 * 同一份定义在两次部署（注册顺序不同）里会产出不同的系统提示词。
 * 修复落在装配期的片段收集域（{@code AssemblyFragments}）：
 * 片段按 {@code (优先级, 贡献能力标识, 能力内序号)} 排序。
 *
 * <p><b>为什么断言落在真实产物上</b>：
 * 断言的对象是<b>装配产出的提示词片段与最终系统提示词</b>，
 * 它们由真实的记忆能力实现贡献、经过真实的装配门面渲染 ——
 * 不是测试自造的片段列表。
 */
class AssemblyDeterminismAndIdempotencyTest {

    @BeforeAll
    static void registerTestModel() {
        E2eTestModel.register();
    }

    @Test
    @DisplayName("10.4-1 同一份定义重复装配，提示词合成结果逐字一致")
    void repeatedAssemblyOfTheSameDefinitionProducesIdenticalOutput(@TempDir Path temp) {
        AgentSpec spec = AgentSpecParser.parse(
                GeneratedProjectFixture.sevenCapabilityDefinitionYaml());
        List<String> registrationOrder = List.of(
                "memory.shortterm", "memory.working", "memory.episodic",
                "rag.generic", "sandbox", "skills", "mcp.client", "tracing", "permission");

        AssemblyOutcome first = assembleWithRegisteredOrder(spec, temp, registrationOrder);
        AssemblyOutcome second = assembleWithRegisteredOrder(spec, temp, registrationOrder);

        assertThat(second.renderedPrompt())
                .as("同一份定义重复装配必须得到逐字相同的系统提示词")
                .isEqualTo(first.renderedPrompt());
        assertThat(second.fragmentContents())
                .as("同一份定义重复装配必须得到逐字相同的提示词片段集合")
                .isEqualTo(first.fragmentContents());
        assertThat(first.handleAvailable())
                .as("重复装配都必须产出可运行实例")
                .isTrue();
        assertThat(second.handleAvailable())
                .as("重复装配都必须产出可运行实例")
                .isTrue();
    }

    @Test
    @DisplayName("10.4-2 改变能力注册顺序，提示词合成结果与装配结果逐字不变")
    void changingCapabilityRegistrationOrderDoesNotChangeTheRenderedPrompt(@TempDir Path temp) {
        AgentSpec spec = AgentSpecParser.parse(
                GeneratedProjectFixture.sevenCapabilityDefinitionYaml());

        // 两种注册顺序：工作记忆与情景记忆互换 ——
        // 两者都贡献 WORKING_MEMORY（400）优先级，是漂移最容易被观察到的一对。
        List<String> forward = List.of(
                "memory.shortterm", "memory.working", "memory.episodic",
                "rag.generic", "sandbox", "skills", "mcp.client", "tracing", "permission");
        List<String> swapped = List.of(
                "memory.shortterm", "memory.episodic", "memory.working",
                "rag.generic", "sandbox", "skills", "mcp.client", "tracing", "permission");

        AssemblyOutcome first = assembleWithRegisteredOrder(spec, temp, forward);
        AssemblyOutcome second = assembleWithRegisteredOrder(spec, temp, swapped);

        assertThat(second.renderedPrompt())
                .as("改变能力注册顺序不得改变提示词合成结果")
                .isEqualTo(first.renderedPrompt());
        assertThat(second.fragmentContents())
                .as("改变能力注册顺序不得改变提示词片段集合")
                .isEqualTo(first.fragmentContents());
        assertThat(first.handleAvailable())
                .as("两种注册顺序都必须产出可运行实例")
                .isTrue();
        assertThat(second.handleAvailable())
                .as("两种注册顺序都必须产出可运行实例")
                .isTrue();
    }

    /**
     * 以指定的能力注册顺序装配，并返回装配产物。
     *
     * @param spec              智能体定义
     * @param temp              部署侧根目录
     * @param registrationOrder 能力注册顺序
     * @return 装配产物
     */
    private static AssemblyOutcome assembleWithRegisteredOrder(
            AgentSpec spec, Path temp, List<String> registrationOrder) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        E2eCapabilityWiring.registerSevenCapabilities(
                registry, temp.resolve("sandbox"), temp.resolve("skills"), registrationOrder);

        AgentAssembler assembler = AgentAssembler.create(registry);
        RuntimeCapabilityContext context =
                RuntimeCapabilityContext.create(spec, new DefaultTenantResolver("default"));
        AgentHandle handle = assembler.assemble(spec, context);

        // 装配域的片段 —— 注册表独占的收集域产出的结果，
        // 与最终写入构建器的系统提示词同源。
        CapabilityAssembly assembly = registry.assemble(
                spec, RuntimeCapabilityContext.create(spec, new DefaultTenantResolver("default")));
        List<PromptFragment> fragments = assembly.promptFragments();

        return new AssemblyOutcome(
                handle.available(),
                new PromptComposer(fragments).render(),
                fragments.stream().map(PromptFragment::content).toList(),
                assembly.capabilities().stream()
                        .map(io.github.itaudio.agentplatform.spi.capability.AgentCapability::id)
                        .toList());
    }

    /**
     * 装配产物。
     *
     * @param handleAvailable 句柄是否可用
     * @param renderedPrompt  渲染后的系统提示词
     * @param fragmentContents 片段内容列表
     * @param assembledCapabilityIds 实际装配的能力标识
     */
    private record AssemblyOutcome(
            boolean handleAvailable,
            String renderedPrompt,
            List<String> fragmentContents,
            List<String> assembledCapabilityIds) {
    }
}
