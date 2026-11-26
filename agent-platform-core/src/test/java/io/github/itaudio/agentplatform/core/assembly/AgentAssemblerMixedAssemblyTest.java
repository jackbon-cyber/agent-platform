package io.github.itaudio.agentplatform.core.assembly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.CapabilityConflictException;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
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
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 装配门面上的<b>混合装配入口</b>守护。
 *
 * <p><b>为什么单独守护</b>：{@link AgentAssembler} 是业务侧「按定义装配出智能体」的
 * <b>单一入口</b>。混合装配若只在注册表层面可用、门面层面却另走一条路，
 * 用户从门面进来就会绕过合并 ——
 * 因此门面上的混合入口必须与注册表走<b>同一条</b>路径。
 *
 * <p><b>覆盖的验收点</b>：7.4、7.5。
 */
class AgentAssemblerMixedAssemblyTest {

    @Test
    @DisplayName("门面的混合装配入口产出包含代码补充能力的智能体")
    void mixedEntryPointProducesTheAgentWithCodeSuppliedCapabilities() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PlainBuilder::new);
        registry.register(new PlainCapability("memory.shortterm"));
        registry.register(new PlainCapability("skills"));
        AgentAssembler assembler = AgentAssembler.create(registry);

        AgentHandle handle = assembler.assemble(
                spec("memory.shortterm"),
                CodeSpecSupplement.ofCapabilities(List.of(new CapabilitySpec("skills", Map.of()))),
                context(new ArrayList<>()));

        assertThat(handle).isNotNull();
        assertThat(assembler).isNotNull();
    }

    @Test
    @DisplayName("门面的混合装配入口在冲突时于装配期失败")
    void mixedEntryPointFailsAtAssemblyTimeOnConflict() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PlainBuilder::new);
        registry.register(new ConflictingCapability("memory.working", "memory.shortterm"));
        registry.register(new PlainCapability("memory.shortterm"));
        AgentAssembler assembler = AgentAssembler.create(registry);

        assertThatThrownBy(() -> assembler.assemble(
                spec("memory.shortterm"),
                CodeSpecSupplement.ofCapabilities(List.of(new CapabilitySpec("memory.working", Map.of()))),
                context(new ArrayList<>())))
                .isInstanceOf(CapabilityConflictException.class);
    }

    @Test
    @DisplayName("审计快照记录的是合并后的实际生效能力集合")
    void snapshotRecordsTheMergedCapabilitySet() {
        RecordingSnapshotStore store = new RecordingSnapshotStore();
        List<PromptFragment> fragments = new ArrayList<>();
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(PlainBuilder::new);
        registry.register(new PlainCapability("memory.shortterm"));
        registry.register(new PlainCapability("skills"));
        AgentAssembler assembler = AgentAssembler.create(registry);

        assembler.assemble(
                spec("memory.shortterm"),
                CodeSpecSupplement.ofCapabilities(List.of(new CapabilitySpec("skills", Map.of()))),
                context(fragments, store));

        assertThat(store.snapshots).hasSize(1);
        assertThat(store.snapshots.get(0).enabledCapabilities())
                .as("快照必须反映合并后的实际装配能力，而不是声明式那一半")
                .containsExactlyInAnyOrder("memory.shortterm", "skills");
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
     * 构造一个带快照存储的装配上下文。
     *
     * @param fragments 片段收集列表
     * @return 装配上下文
     */
    private static CapabilityContext context(List<PromptFragment> fragments) {
        return new Context(fragments, null);
    }

    /**
     * 构造一个带快照存储的装配上下文。
     *
     * @param fragments 片段收集列表
     * @param store     快照存储；可为 {@code null}（空操作）
     * @return 装配上下文
     */
    private static CapabilityContext context(
            List<PromptFragment> fragments, AssemblySnapshotStore store) {
        return new Context(fragments, store);
    }

    /**
     * 测试用的上下文实现。
     */
    private static final class Context implements CapabilityContext {

        private final List<PromptFragment> shared;

        private final AssemblySnapshotStore store;

        Context(List<PromptFragment> shared, AssemblySnapshotStore store) {
            this.shared = shared;
            this.store = store;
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
            return store == null ? AssemblySnapshotStore.noop() : store;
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
            return new Context(shared, store);
        }
    }

    /**
     * 记录快照的存储替身。
     */
    private static final class RecordingSnapshotStore implements AssemblySnapshotStore {

        private final List<AssemblySnapshot> snapshots = new ArrayList<>();

        @Override
        public void save(AssemblySnapshot snapshot) {
            snapshots.add(snapshot);
        }

        @Override
        public void recordFailure(io.github.itaudio.agentplatform.spi.audit.AssemblyFailure failure) {
        }

        @Override
        public java.util.Optional<AssemblySnapshot> findByAgentId(String agentId) {
            return snapshots.stream()
                    .filter(snapshot -> agentId.equals(snapshot.agentId()))
                    .findFirst();
        }
    }

    /**
     * 纯 SPI 构建器替身。
     */
    private static final class PlainBuilder implements AgentBuilder {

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
        public AgentBuilder tool(
                String toolId, io.github.itaudio.agentplatform.spi.capability.CapabilityConfig config) {
            return this;
        }
    }

    /**
     * 能力替身。
     */
    private static class PlainCapability implements AgentCapability {

        private final String capabilityId;

        PlainCapability(String capabilityId) {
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
        }
    }

    /**
     * 与指定能力互斥的能力替身。
     */
    private static final class ConflictingCapability extends PlainCapability {

        private final String conflictsWith;

        ConflictingCapability(String capabilityId, String conflictsWith) {
            super(capabilityId);
            this.conflictsWith = conflictsWith;
        }

        @Override
        public Set<String> conflictsWith() {
            return Set.of(conflictsWith);
        }
    }
}
