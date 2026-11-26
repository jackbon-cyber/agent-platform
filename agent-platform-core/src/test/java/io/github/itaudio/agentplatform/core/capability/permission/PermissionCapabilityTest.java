package io.github.itaudio.agentplatform.core.capability.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 权限能力的行为守护。
 *
 * <p>覆盖：平台策略 → 框架权限上下文的接线、三级策略（允许/询问/拒绝）的
 * 逐工具表达、默认策略的落地，以及非法配置的装配期拒绝。
 *
 * <p><b>断言方式</b>：core 层不得出现任何框架类型，
 * 故此处经 adapter 的框架无关投影 {@code PermissionRules} 断言接线结果；
 * 框架侧「拒绝不被执行 / 询问触发挂起」的真实行为由 adapter 层的
 * {@code PermissionFacadeTest} 与框架自身守护。
 */
class PermissionCapabilityTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    void denyPolicyIsAppliedToTheBuilder() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of("defaultPolicy", "DENY")));

        assertThat(fixture.builder.permissionRules()).isNotNull();
        assertThat(fixture.builder.permissionRules().defaultPolicy()).isEqualTo(PermissionPolicy.DENY);
    }

    @Test
    void allowPolicyIsAppliedToTheBuilder() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of("defaultPolicy", "ALLOW")));

        assertThat(fixture.builder.permissionRules().defaultPolicy()).isEqualTo(PermissionPolicy.ALLOW);
    }

    @Test
    void askPolicyIsAppliedToTheBuilder() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of("defaultPolicy", "REQUIRE_APPROVAL")));

        assertThat(fixture.builder.permissionRules().defaultPolicy())
                .isEqualTo(PermissionPolicy.REQUIRE_APPROVAL);
    }

    @Test
    void requireApprovalFromSpecIsParsedAndTakesEffect() {
        // R-T4-F4：spec 里写 defaultPolicy=REQUIRE_APPROVAL 能被正确解析并生效。
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of(
                "defaultPolicy", "REQUIRE_APPROVAL",
                "perTool", Map.of("run_shell", "REQUIRE_APPROVAL"))));

        assertThat(fixture.builder.permissionRules().defaultPolicy())
                .isEqualTo(PermissionPolicy.REQUIRE_APPROVAL);
        assertThat(fixture.builder.permissionRules().approvalTools())
                .containsExactly("run_shell");
    }

    @Test
    void perToolVocabularyIsIdenticalToTheDefaultPolicyVocabulary() {
        // R-T4-F4：perTool 的值域与默认策略完全一致。
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of(
                "defaultPolicy", "ALLOW",
                "perTool", Map.of(
                        "a", "ALLOW",
                        "b", "REQUIRE_APPROVAL",
                        "c", "DENY"))));

        assertThat(fixture.builder.permissionRules().allowTools()).containsExactly("a");
        assertThat(fixture.builder.permissionRules().approvalTools()).containsExactly("b");
        assertThat(fixture.builder.permissionRules().denyTools()).containsExactly("c");
    }

    @Test
    void perToolPoliciesAreExpressedAsExplicitRules() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of(
                "defaultPolicy", "ALLOW",
                "perTool", Map.of(
                        "rm_rf", "DENY",
                        "run_shell", "REQUIRE_APPROVAL",
                        "read_file", "ALLOW"))));

        assertThat(fixture.builder.permissionRules().denyTools()).containsExactly("rm_rf");
        assertThat(fixture.builder.permissionRules().approvalTools()).containsExactly("run_shell");
        assertThat(fixture.builder.permissionRules().allowTools()).containsExactly("read_file");
    }

    @Test
    void unspecifiedPolicyDefaultsToDeny() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of()));

        // 未显式配置时按「默认拒绝」处理 —— 权限能力不得默认放行
        assertThat(fixture.builder.permissionRules().defaultPolicy()).isEqualTo(PermissionPolicy.DENY);
    }

    @Test
    void unknownDefaultPolicyIsRejectedAtAssemblyTime() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec("permission", Map.of("defaultPolicy", "MAGIC"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("defaultPolicy");
    }

    @Test
    void unknownPerToolPolicyIsRejectedAtAssemblyTime() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec("permission", Map.of(
                        "defaultPolicy", "ALLOW",
                        "perTool", Map.of("rm_rf", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rm_rf");
    }

    @Test
    void unknownToolNameIsRejectedAtAssemblyTime() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        // 未知工具名不得静默放行 —— 装配期即拒绝
        assertThatThrownBy(() -> fixture.assemble(spec("permission", Map.of(
                        "defaultPolicy", "ALLOW",
                        "perTool", Map.of("not_declared_tool", "DENY"),
                        "knownTools", List.of("rm_rf")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not_declared_tool");
    }

    @Test
    void permissionCapabilityDoesNotContributePromptFragments() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec("permission", Map.of("defaultPolicy", "DENY")));

        assertThat(fixture.memoryFragments()).isEmpty();
    }

    @Test
    void specWithoutPermissionCapabilityRegistersNoPermissionRules() {
        PermissionCapability capability = new PermissionCapability();
        PermissionFixture fixture = new PermissionFixture(capability);

        fixture.assemble(spec());

        assertThat(fixture.builder.permissionRules()).isNull();
    }

    @Test
    void capabilityIdIsInsideTheContractTable() {
        assertThat(PermissionCapability.CAPABILITY_ID).isEqualTo("permission");
    }

    @Test
    void platformBuilderIsRequiredForCapabilityWiring() {
        PermissionCapability capability = new PermissionCapability();

        assertThatThrownBy(() -> PlatformBuilders.requirePlatformBuilder(
                        new io.github.itaudio.agentplatform.spi.capability.AgentBuilder() {
                            @Override
                            public io.github.itaudio.agentplatform.spi.capability.AgentBuilder name(String name) {
                                return this;
                            }

                            @Override
                            public io.github.itaudio.agentplatform.spi.capability.AgentBuilder sysPrompt(String sysPrompt) {
                                return this;
                            }

                            @Override
                            public io.github.itaudio.agentplatform.spi.capability.AgentBuilder model(String model) {
                                return this;
                            }

                            @Override
                            public io.github.itaudio.agentplatform.spi.capability.AgentBuilder tool(
                                    String toolId,
                                    io.github.itaudio.agentplatform.spi.capability.CapabilityConfig config) {
                                return this;
                            }
                        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("平台侧构建器");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 权限能力的装配夹具。 */
    private static final class PermissionFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的构建器。 */
        private HarnessAgentBuilder builder;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        PermissionFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            this.builder = (HarnessAgentBuilder) assembly.builder();
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
        }

        List<PromptFragment> memoryFragments() {
            return fragments.stream()
                    .filter(fragment -> fragment.priority() != PromptPriority.BASE)
                    .toList();
        }
    }

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(String capabilityId, Map<String, Object> config) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec(capabilityId, config)),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份不含任何能力声明的定义。 */
    private static AgentSpec spec() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        List<PromptFragment> fragments = new ArrayList<>();
        return new Context(spec, null, fragments);
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        private final AgentSpec spec;
        private final String capabilityId;
        private final List<PromptFragment> shared;

        Context(AgentSpec spec, String capabilityId, List<PromptFragment> shared) {
            this.spec = spec;
            this.capabilityId = capabilityId;
            this.shared = shared;
        }

        @Override
        public AgentSpec spec() {
            return spec;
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
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority == null || content == null || content.isBlank()) {
                return;
            }
            shared.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(shared);
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return new Context(spec, childCapabilityId, shared);
        }
    }
}
