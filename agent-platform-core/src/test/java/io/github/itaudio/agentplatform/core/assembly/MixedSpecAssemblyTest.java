package io.github.itaudio.agentplatform.core.assembly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.registry.CapabilityConflictException;
import io.github.itaudio.agentplatform.core.registry.CapabilityMissingException;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 声明式与代码式定义的<b>混合装配</b>守护。
 *
 * <p><b>覆盖的验收点</b>：
 * <ul>
 *   <li>7.4 —— 合并后能力集合完整装配，遵循<b>相同的</b>依赖与冲突规则；</li>
 *   <li>7.5 —— 代码式定义<b>不得绕过</b>装配期检测：
 *       冲突场景在<b>装配期</b>失败。</li>
 * </ul>
 *
 * <p><b>为什么用「声明冲突/依赖的能力替身」而不是真实能力</b>：
 * 契约全表里的 14 项能力中，目前没有任何一项声明了
 * {@code requires()} 或 {@code conflictsWith()} ——
 * 检测机制存在于注册表，但真实能力尚未用到它。
 * 若不引入声明了冲突与依赖的替身，
 * 「混合装配遵循相同规则」与「代码补充不绕过检测」这两条就<b>无法被证伪</b> ——
 * 测试会永远绿，却什么也没验证。
 * 替身声明真实的 {@code requires()} / {@code conflictsWith()}，
 * 走的是注册表<b>同一套</b>检测代码。
 */
class MixedSpecAssemblyTest {

    @Test
    @DisplayName("合并后的能力集合被完整装配 —— 声明式与代码式的都在")
    void mergedCapabilitiesAreFullyAssembled() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        registry.register(new TestCapability("memory.shortterm"));
        registry.register(new TestCapability("memory.working"));
        registry.register(new TestCapability("skills"));

        AgentSpec declarative = spec("memory.shortterm");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("memory.working", Map.of()),
                new CapabilitySpec("skills", Map.of("enabledSkills", List.of("a")))));

        CapabilityAssembly assembly = registry.assemble(
                SpecMerger.merge(declarative, supplement), context());

        assertThat(assembly.capabilities())
                .as("合并后的能力集合必须完整装配")
                .extracting(AgentCapability::id)
                .containsExactlyInAnyOrder("memory.shortterm", "memory.working", "skills");
    }

    @Test
    @DisplayName("合并结果的能力清单确实来自合并器 —— 不是把声明式清单直接透传")
    void mergedSpecActuallyGoesThroughTheMergeHelper() {
        // 这条守护针对一类具体缺陷：合并器里定义了 mergeCapabilities，
        // 但 merge() 却把 declarative.capabilities() 直接透传 ——
        // 于是代码补充的能力在装配期**静默消失**，
        // 而所有「合并后装配成功」的断言仍可能通过（因为声明式那半是齐的）。
        //
        // 这里从**语义**上钉死：合并结果的能力清单必须包含仅由代码补充的那一项。
        AgentSpec declarative = spec("memory.shortterm");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("skills", Map.of("enabledSkills", List.of("a")))));

        AgentSpec merged = SpecMerger.merge(declarative, supplement);

        assertThat(merged.capabilities())
                .as("合并结果必须包含仅由代码补充的能力 —— "
                        + "若这里失败，说明 merge() 绕过了合并器")
                .extracting(CapabilitySpec::id)
                .containsExactly("memory.shortterm", "skills");
    }

    @Test
    @DisplayName("代码补充的能力同样参与依赖检测 —— 依赖缺失时装配期失败")
    void codeSuppliedCapabilitiesParticipateInDependencyDetection() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        // 依赖方：要求 memory.shortterm。
        registry.register(new TestCapability("skills", Set.of("memory.shortterm"), Set.of()));
        registry.register(new TestCapability("memory.shortterm"));

        AgentSpec declarative = spec("skills");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("memory.shortterm", Map.of())));

        // 合并后依赖满足 —— 装配成功。
        CapabilityAssembly assembly = registry.assemble(
                SpecMerger.merge(declarative, supplement), context());
        assertThat(assembly.capabilities()).hasSize(2);

        // 只声明依赖方、不补充被依赖方 —— 装配期失败。
        assertThatThrownBy(() -> registry.assemble(
                SpecMerger.merge(spec("skills"), CodeSpecSupplement.ofCapabilities(List.of())),
                context()))
                .isInstanceOf(CapabilityMissingException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage())
                        .contains("skills")
                        .contains("memory.shortterm"));
    }

    @Test
    @DisplayName("代码补充的能力与声明式能力互斥时装配期失败 —— 不绕过冲突检测")
    void codeSuppliedCapabilitiesCannotBypassConflictDetection() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        // 与 memory.shortterm 互斥。
        registry.register(new TestCapability("memory.working", Set.of(), Set.of("memory.shortterm")));
        registry.register(new TestCapability("memory.shortterm"));

        AgentSpec declarative = spec("memory.shortterm");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("memory.working", Map.of())));

        assertThatThrownBy(() -> registry.assemble(
                SpecMerger.merge(declarative, supplement), context()))
                .as("代码补充的能力与声明式能力互斥时装配期必须失败")
                .isInstanceOf(CapabilityConflictException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage())
                        .contains("memory.shortterm")
                        .contains("memory.working"));
    }

    @Test
    @DisplayName("纯声明式场景出现同样的互斥时也失败 —— 混合场景与纯声明式场景规则一致")
    void pureDeclarativeConflictsFailTheSameWay() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        registry.register(new TestCapability("memory.working", Set.of(), Set.of("memory.shortterm")));
        registry.register(new TestCapability("memory.shortterm"));

        AgentSpec declarative = spec("memory.shortterm", "memory.working");

        assertThatThrownBy(() -> registry.assemble(declarative, context()))
                .isInstanceOf(CapabilityConflictException.class);
    }

    @Test
    @DisplayName("混合装配与纯声明式装配对同一份定义得到相同的能力集合与顺序")
    void mixedAssemblyMatchesPureDeclarativeAssembly() {
        // ① 纯声明式：一份包含全部三项能力的定义。
        DefaultCapabilityRegistry pureRegistry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        pureRegistry.register(new TestCapability("memory.shortterm", Set.of(), Set.of()));
        pureRegistry.register(new TestCapability("memory.working", Set.of("memory.shortterm"), Set.of()));
        pureRegistry.register(new TestCapability("skills"));

        AgentSpec fullDeclarative = spec("skills", "memory.shortterm", "memory.working");
        CapabilityAssembly pure = pureRegistry.assemble(fullDeclarative, context());

        // ② 混合：声明式只声明 skills，代码补充另两项。
        //    合并后的有效能力集合与 ① 完全相同 —— 因此装配结果也必须相同。
        DefaultCapabilityRegistry mixedRegistry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        mixedRegistry.register(new TestCapability("memory.shortterm", Set.of(), Set.of()));
        mixedRegistry.register(new TestCapability("memory.working", Set.of("memory.shortterm"), Set.of()));
        mixedRegistry.register(new TestCapability("skills"));

        CapabilityAssembly mixed = mixedRegistry.assemble(
                SpecMerger.merge(spec("skills"), CodeSpecSupplement.ofCapabilities(List.of(
                        new CapabilitySpec("memory.shortterm", Map.of()),
                        new CapabilitySpec("memory.working", Map.of())))),
                context());

        assertThat(mixed.capabilities())
                .as("混合装配必须与纯声明式装配得到相同的能力集合与顺序")
                .extracting(AgentCapability::id)
                .containsExactlyElementsOf(
                        pure.capabilities().stream().map(AgentCapability::id).toList());
    }

    @Test
    @DisplayName("代码补充的能力配置真正生效 —— 能力读到的是合并后的配置")
    void codeSuppliedCapabilityConfigReallyTakesEffect() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        ConfigReadingCapability capability = new ConfigReadingCapability("skills");
        registry.register(capability);

        AgentSpec declarative = spec("skills");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("skills", Map.of("enabledSkills", List.of("refund-policy")))));

        registry.assemble(SpecMerger.merge(declarative, supplement), context());

        assertThat(capability.observedConfig)
                .as("能力必须读到代码补充的配置 —— 否则「登记但不生效」")
                .containsEntry("enabledSkills", List.of("refund-policy"));
    }

    @Test
    @DisplayName("代码补充的配置覆盖声明式的同名能力配置")
    void codeSuppliedConfigOverridesTheDeclarativeOne() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        ConfigReadingCapability capability = new ConfigReadingCapability("skills");
        registry.register(capability);

        AgentSpec declarative = specWithCapability("skills", Map.of("enabledSkills", List.of("old")));
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("skills", Map.of("enabledSkills", List.of("new")))));

        registry.assemble(SpecMerger.merge(declarative, supplement), context());

        assertThat(capability.observedConfig)
                .containsEntry("enabledSkills", List.of("new"));
    }

    @Test
    @DisplayName("合并后的能力集合不产生重复能力")
    void mergingDoesNotProduceDuplicateCapabilities() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        registry.register(new TestCapability("skills"));

        AgentSpec merged = SpecMerger.merge(
                spec("skills"),
                CodeSpecSupplement.ofCapabilities(List.of(new CapabilitySpec("skills", Map.of()))));

        assertThat(merged.capabilities())
                .as("同标识的能力只能有一条声明")
                .hasSize(1);
    }

    @Test
    @DisplayName("装配失败不留残留 —— 冲突失败后能力状态回到未装配")
    void failedAssemblyLeavesNoResidualState() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(RecordingBuilder::new);
        StatefulCapability conflicting = new StatefulCapability("memory.working", Set.of(), Set.of("memory.shortterm"));
        registry.register(conflicting);
        registry.register(new StatefulCapability("memory.shortterm", Set.of(), Set.of()));

        AgentSpec declarative = spec("memory.shortterm");
        CodeSpecSupplement supplement = CodeSpecSupplement.ofCapabilities(List.of(
                new CapabilitySpec("memory.working", Map.of())));

        assertThatThrownBy(() -> registry.assemble(
                SpecMerger.merge(declarative, supplement), context()))
                .isInstanceOf(CapabilityConflictException.class);

        assertThat(conflicting.assembled)
                .as("装配失败后不得残留「已装配」状态")
                .isFalse();
    }

    @Test
    @DisplayName("合并器在没有代码补充时原样返回声明式定义")
    void mergeWithoutSupplementReturnsTheOriginal() {
        AgentSpec declarative = spec("memory.shortterm");

        assertThat(SpecMerger.merge(declarative, null)).isSameAs(declarative);
        assertThat(SpecMerger.merge(declarative, new CodeSpecSupplement())).isSameAs(declarative);
    }

    @Test
    @DisplayName("合并器在只有代码补充时产出带身份标识的定义")
    void mergeWithOnlySupplementProducesAnIdentifiedSpec() {
        AgentSpec merged = SpecMerger.merge(
                null,
                CodeSpecSupplement.ofCapabilities(List.of(new CapabilitySpec("skills", Map.of()))));

        assertThat(merged).isNotNull();
        assertThat(merged.metadata().name())
                .as("装配器要求定义带身份标识，否则无法审计")
                .isNotBlank();
        assertThat(merged.capabilities()).hasSize(1);
    }

    @Test
    @DisplayName("工具声明同样被合并 —— 代码式工具覆盖同名声明式工具")
    void toolsAreMergedToo() {
        AgentSpec declarative = specWithTool("search", "DENY");

        AgentSpec merged = SpecMerger.merge(declarative, new CodeSpecSupplement(
                List.of(),
                List.of(new ToolSpec("search", "ALLOW", Map.of()))));

        assertThat(merged.tools()).hasSize(1);
        assertThat(merged.tools().get(0).permissionPolicy()).isEqualTo("ALLOW");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一份带指定能力标识的声明式定义。
     *
     * @param capabilityIds 能力标识
     * @return 智能体定义
     */
    private static AgentSpec spec(String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String id : capabilityIds) {
            capabilities.add(new CapabilitySpec(id, Map.of()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("mixed-agent", "1.0.0", "混合装配测试", "owner"),
                new ModelSpec("openai", "gpt-4.1", Map.of()),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造一份带指定能力及其配置的声明式定义。
     *
     * @param capabilityId 能力标识
     * @param config       能力配置
     * @return 智能体定义
     */
    private static AgentSpec specWithCapability(String capabilityId, Map<String, Object> config) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("mixed-agent", "1.0.0", "混合装配测试", "owner"),
                new ModelSpec("openai", "gpt-4.1", Map.of()),
                "基础提示词",
                List.of(new CapabilitySpec(capabilityId, config)),
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造一份带指定工具的声明式定义。
     *
     * @param toolId   工具标识
     * @param policy   权限策略
     * @return 智能体定义
     */
    private static AgentSpec specWithTool(String toolId, String policy) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("mixed-agent", "1.0.0", "混合装配测试", "owner"),
                new ModelSpec("openai", "gpt-4.1", Map.of()),
                "基础提示词",
                List.of(),
                List.of(new ToolSpec(toolId, policy, Map.of())),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造一个根上下文。
     *
     * @return 装配上下文
     */
    private static CapabilityContext context() {
        List<PromptFragment> fragments = new ArrayList<>();
        return new Context(fragments);
    }

    /**
     * 测试用的上下文实现。
     */
    private static final class Context implements CapabilityContext {

        private final List<PromptFragment> shared;

        Context(List<PromptFragment> shared) {
            this.shared = shared;
        }

        @Override
        public AgentSpec spec() {
            return null;
        }

        @Override
        public String tenantId() {
            return "tenant-1";
        }

        @Override
        public CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return AssemblySnapshotStore.noop();
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority != null && content != null && !content.isBlank()) {
                shared.add(new PromptFragment(priority, content));
            }
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(shared);
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return new Context(shared);
        }
    }

    /**
     * 记录装配动作的构建器替身 —— 纯 SPI 契约，不含框架类型。
     */
    private static final class RecordingBuilder implements AgentBuilder {

        @Override
        public AgentBuilder name(String name) {
            return this;
        }

        @Override
        public AgentBuilder sysPrompt(String sysPrompt) {
            return this;
        }

        @Override
        public AgentBuilder model(String model) {
            return this;
        }

        @Override
        public AgentBuilder tool(String toolId, io.github.itaudio.agentplatform.spi.capability.CapabilityConfig config) {
            return this;
        }
    }

    /**
     * 可声明依赖与冲突的能力替身。
     *
     * @param capabilityId 能力标识
     * @param requires     依赖的能力标识
     * @param conflicts    互斥的能力标识
     */
    private static class TestCapability implements AgentCapability {

        private final String capabilityId;

        private final Set<String> requires;

        private final Set<String> conflicts;

        TestCapability(String capabilityId) {
            this(capabilityId, Set.of(), Set.of());
        }

        TestCapability(String capabilityId, Set<String> requires, Set<String> conflicts) {
            this.capabilityId = capabilityId;
            this.requires = requires;
            this.conflicts = conflicts;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public Set<String> requires() {
            return requires;
        }

        @Override
        public Set<String> conflictsWith() {
            return conflicts;
        }

        @Override
        public void validate(CapabilityContext context) {
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
        }
    }

    /**
     * 记录自身装配态的能力替身 —— 用于验证失败路径不留残留。
     */
    private static final class StatefulCapability implements AgentCapability {

        private final String capabilityId;

        private final Set<String> requires;

        private final Set<String> conflicts;

        /** 是否处于已装配态。 */
        private boolean assembled;

        StatefulCapability(String capabilityId, Set<String> requires, Set<String> conflicts) {
            this.capabilityId = capabilityId;
            this.requires = requires;
            this.conflicts = conflicts;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public Set<String> requires() {
            return requires;
        }

        @Override
        public Set<String> conflictsWith() {
            return conflicts;
        }

        @Override
        public void validate(CapabilityContext context) {
        }

        @Override
        public void onAssemblyStart() {
            this.assembled = false;
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            this.assembled = true;
        }
    }

    /**
     * 读取自身配置的能力替身 —— 用于验证配置真的生效。
     */
    private static final class ConfigReadingCapability implements AgentCapability {

        private final String capabilityId;

        /** 装配期观察到的配置。 */
        private Map<String, Object> observedConfig = Map.of();

        ConfigReadingCapability(String capabilityId) {
            this.capabilityId = capabilityId;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public void validate(CapabilityContext context) {
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            Map<String, Object> config = new LinkedHashMap<>();
            for (CapabilitySpec capability : context.spec().capabilities()) {
                if (capabilityId.equals(capability.id())) {
                    config.putAll(capability.config());
                }
            }
            this.observedConfig = Map.copyOf(config);
        }
    }
}
