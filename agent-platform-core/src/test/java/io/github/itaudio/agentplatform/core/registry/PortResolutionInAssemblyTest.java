package io.github.itaudio.agentplatform.core.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.port.PortCapabilityMismatchException;
import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口解析接入装配流程的语义守护。
 *
 * <p><b>本类守护三件事</b>：
 * <ol>
 *   <li><b>向后兼容</b>：{@link AssemblySnapshot} 新增端口解析段后，
 *       旧的六分量构造调用点与历史快照 JSON 仍必须可用 ——
 *       审计留痕不能因为新增一个字段而断掉；</li>
 *   <li><b>装配期能力校验</b>：定义声明的能力要求与实现声明的能力维度不符时，
 *       必须在<b>装配期</b>失败，且异常消息同时含端口标识、期望值与实际值；</li>
 *   <li><b>失败不产出成功快照</b>：装配失败时不得留下成功快照。</li>
 * </ol>
 *
 * <p><b>为什么能力校验必须在装配期</b>：向量维度不匹配这件事，
 * 若推迟到运行期才暴露，症状会表现为「检索结果莫名其妙为空」——
 * 离病因极远。装配期失败能让人在部署那一刻就知道「装的实现和定义要的不是一个东西」。
 */
class PortResolutionInAssemblyTest {

    /** 端口标识 —— 检索层。 */
    private static final String RETRIEVAL = "retrieval.vector";

    /** 端口标识 —— 消息总线层。 */
    private static final String MESSAGE_BUS = "message.bus";

    /** 期望的向量维度。 */
    private static final String EXPECTED_DIMENSION = "1024";

    /** 实际的向量维度。 */
    private static final String ACTUAL_DIMENSION = "768";

    /**
     * 框架在装配期就要解析模型标识 —— 测试环境没有真实模型，
     * 因此先注册一个只存在于测试期的命名模型。
     */
    @org.junit.jupiter.api.BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("旧的六分量构造仍然可用 —— 新增分量不得破坏既有构造调用点")
    void legacySixComponentConstructorStillCompilesAndYieldsEmptyPortResolutions() {
        AssemblySnapshot snapshot = new AssemblySnapshot(
                "agent-1",
                "1.0.0",
                Set.of("memory.shortterm"),
                "gpt-4o",
                Map.of("execution", Duration.ofMillis(120_000L)),
                Instant.parse("2026-11-19T00:00:00Z"));

        assertThat(snapshot.portResolutions())
                .as("旧构造点产出的快照必须带空的端口解析段")
                .isEmpty();
    }

    @Test
    @DisplayName("历史快照 JSON 仍能反序列化 —— 审计留痕不能因新增字段而断掉")
    void legacySnapshotJsonStillDeserializes() throws Exception {
        String legacyJson = """
                {
                  "agentId": "agent-1",
                  "specVersion": "1.0.0",
                  "enabledCapabilities": ["memory.shortterm"],
                  "effectiveModel": "gpt-4o",
                  "timeouts": {"execution": 120000},
                  "assembledAt": "2026-11-19T00:00:00Z"
                }
                """;

        AssemblySnapshot restored = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .readValue(legacyJson, AssemblySnapshot.class);

        assertThat(restored.agentId()).isEqualTo("agent-1");
        assertThat(restored.portResolutions())
                .as("历史快照没有端口解析段，反序列化后必须为空列表而不是 null")
                .isEmpty();
    }

    @Test
    @DisplayName("含端口解析段的快照能记录选中的实现与能力维度")
    void snapshotCarriesPortResolutions() {
        PortResolution resolution = new PortResolution(
                RETRIEVAL,
                "pgvector-impl",
                false,
                null,
                PortCapability.of(PortCapability.VECTOR_DIMENSION, EXPECTED_DIMENSION));

        AssemblySnapshot snapshot = new AssemblySnapshot(
                "agent-1",
                "1.0.0",
                Set.of(),
                "gpt-4o",
                Map.of(),
                Instant.parse("2026-11-19T00:00:00Z"),
                List.of(resolution));

        assertThat(snapshot.portResolutions()).hasSize(1);
        assertThat(snapshot.portResolutions().get(0).portId()).isEqualTo(RETRIEVAL);
        assertThat(snapshot.portResolutions().get(0).capability()
                .attribute(PortCapability.VECTOR_DIMENSION))
                .contains(EXPECTED_DIMENSION);
    }

    @Test
    @DisplayName("装配期能力校验 —— 维度不符时失败，消息含端口标识、期望值与实际值")
    void capabilityMismatchFailsAtAssemblyTimeWithDiagnosticMessage() {
        DefaultCapabilityRegistry registry = registryWithDimension(ACTUAL_DIMENSION);
        AgentSpec spec = specWithDimensionRequirement(EXPECTED_DIMENSION);

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .as("维度不符必须在装配期失败 —— 推迟到运行期会让错误离现场太远")
                .isInstanceOf(PortCapabilityMismatchException.class)
                .hasMessageContaining(RETRIEVAL)
                .hasMessageContaining(EXPECTED_DIMENSION)
                .hasMessageContaining(ACTUAL_DIMENSION);
    }

    @Test
    @DisplayName("能力不匹配的异常携带端口标识、能力维度、期望值与实际值")
    void capabilityMismatchExceptionCarriesFullDiagnosticPayload() {
        DefaultCapabilityRegistry registry = registryWithDimension(ACTUAL_DIMENSION);
        AgentSpec spec = specWithDimensionRequirement(EXPECTED_DIMENSION);

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .satisfies(thrown -> {
                    PortCapabilityMismatchException failure =
                            (PortCapabilityMismatchException) thrown;
                    assertThat(failure.portId()).isEqualTo(RETRIEVAL);
                    assertThat(failure.dimension()).isEqualTo(PortCapability.VECTOR_DIMENSION);
                    assertThat(failure.expected()).isEqualTo(EXPECTED_DIMENSION);
                    assertThat(failure.actual()).isEqualTo(ACTUAL_DIMENSION);
                });
    }

    @Test
    @DisplayName("装配失败时不产出成功快照")
    void failedAssemblyProducesNoSuccessfulSnapshot() {
        DefaultCapabilityRegistry registry = registryWithDimension(ACTUAL_DIMENSION);
        AgentSpec spec = specWithDimensionRequirement(EXPECTED_DIMENSION);
        RecordingSnapshotStore store = new RecordingSnapshotStore();

        assertThatThrownBy(() -> registry.assemble(spec, contextWithStore(spec, store)))
                .isInstanceOf(PortCapabilityMismatchException.class);

        assertThat(store.saved)
                .as("装配失败不得留下成功快照 —— 否则审计会把失败的装配记成成功的")
                .isEmpty();
    }

    @Test
    @DisplayName("能力维度相符时装配成功，解析结果进入装配结果")
    void matchingCapabilityPassesAndResolutionIsVisible() {
        DefaultCapabilityRegistry registry = registryWithDimension(EXPECTED_DIMENSION);
        AgentSpec spec = specWithDimensionRequirement(EXPECTED_DIMENSION);

        var assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.portResolutions())
                .as("解析结果必须出现在装配结果里 —— 快照据此记录降级事实")
                .hasSize(1);
        assertThat(assembly.portResolutions().get(0).portId()).isEqualTo(RETRIEVAL);
        assertThat(assembly.portResolutions().get(0).implementationId()).isEqualTo("vector-impl");
    }

    @Test
    @DisplayName("降级实现被选中时解析结果显式标记降级并带上原因")
    void degradedImplementationIsMarkedExplicitly() {
        DefaultPortRegistry portRegistry = new DefaultPortRegistry();
        portRegistry.register(new PortImplementationDescriptor(
                "vector-degraded", RETRIEVAL, PortCapability.of(), true, 10));
        DefaultCapabilityRegistry registry =
                new DefaultCapabilityRegistry(HarnessAgentBuilder::new, portRegistry);
        AgentSpec spec = specWithPortSelection(
                new PortSelection(RETRIEVAL, "vector-degraded", Map.of()));

        var assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.portResolutions().get(0).degraded())
                .as("降级必须显式可见，不得静默")
                .isTrue();
        assertThat(assembly.portResolutions().get(0).degradationReason())
                .as("降级必须带原因，否则快照里只看到降级标记却不知为何")
                .isNotBlank();
    }

    @Test
    @DisplayName("同一端口的重复端口选择声明在装配期失败 —— 不得由列表顺序静默裁决")
    void duplicatePortSelectionForSamePortFailsAtAssemblyTime() {
        DefaultPortRegistry portRegistry = new DefaultPortRegistry();
        portRegistry.register(new PortImplementationDescriptor(
                "impl-a", MESSAGE_BUS, PortCapability.of(), false, 10));
        portRegistry.register(new PortImplementationDescriptor(
                "impl-b", MESSAGE_BUS, PortCapability.of(), false, 20));
        DefaultCapabilityRegistry registry =
                new DefaultCapabilityRegistry(HarnessAgentBuilder::new, portRegistry);
        AgentSpec spec = specWithPortSelections(
                new PortSelection(MESSAGE_BUS, "impl-a", Map.of()),
                new PortSelection(MESSAGE_BUS, "impl-b", Map.of()));

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .as("同一端口的重复选择是定义侧作者错误 —— 必须装配期失败，不得由列表顺序静默裁决")
                .hasMessageContaining(MESSAGE_BUS);
    }

    @Test
    @DisplayName("未接入端口注册表却声明了端口选择时装配失败")
    void declaringPortSelectionWithoutPortRegistryFailsAtAssemblyTime() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        AgentSpec spec = specWithPortSelection(
                new PortSelection(RETRIEVAL, "vector-impl", Map.of()));

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .as("声明了却没人实现会被无声吞掉 —— 必须装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("端口注册表");
    }

    @Test
    @DisplayName("定义未声明端口选择时不接入端口注册表也能装配 —— 空注册表是可达状态")
    void assemblyWithoutPortSelectionWorksWithoutPortRegistry() {
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
        AgentSpec spec = specWithoutPortSelection();

        var assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.portResolutions())
                .as("未声明端口选择时解析段为空列表")
                .isEmpty();
    }

    @Test
    @DisplayName("装配门面把端口解析结果写进快照")
    void assemblerWritesPortResolutionsIntoSnapshot() {
        DefaultPortRegistry portRegistry = new DefaultPortRegistry();
        portRegistry.register(new PortImplementationDescriptor(
                "vector-impl",
                RETRIEVAL,
                PortCapability.of(PortCapability.VECTOR_DIMENSION, EXPECTED_DIMENSION),
                false,
                10));
        DefaultCapabilityRegistry registry =
                new DefaultCapabilityRegistry(HarnessAgentBuilder::new, portRegistry);
        RecordingSnapshotStore store = new RecordingSnapshotStore();
        AgentSpec spec = specWithDimensionRequirement(EXPECTED_DIMENSION);

        io.github.itaudio.agentplatform.core.AgentAssembler.create(registry)
                .assemble(spec, contextWithStore(spec, store));

        assertThat(store.saved).hasSize(1);
        assertThat(store.saved.get(0).portResolutions())
                .as("快照必须记录端口解析结果 —— 否则「这次装的是谁」无从追溯")
                .hasSize(1);
        assertThat(store.saved.get(0).portResolutions().get(0).portId()).isEqualTo(RETRIEVAL);
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一份注册了指定向量维度实现的注册表。
     *
     * @param dimension 实现声明的向量维度
     * @return 能力注册表
     */
    private static DefaultCapabilityRegistry registryWithDimension(String dimension) {
        DefaultPortRegistry portRegistry = new DefaultPortRegistry();
        portRegistry.register(new PortImplementationDescriptor(
                "vector-impl",
                RETRIEVAL,
                PortCapability.of(PortCapability.VECTOR_DIMENSION, dimension),
                false,
                10));
        return new DefaultCapabilityRegistry(HarnessAgentBuilder::new, portRegistry);
    }

    /**
     * 构造一份「定义声明了向量维度要求」的定义。
     *
     * @param requiredDimension 定义要求的向量维度
     * @return 智能体定义
     */
    private static AgentSpec specWithDimensionRequirement(String requiredDimension) {
        return specWithPortSelection(new PortSelection(
                RETRIEVAL,
                "vector-impl",
                Map.of(PortSelection.REQUIRED_CAPABILITY,
                        Map.of(PortCapability.VECTOR_DIMENSION, requiredDimension))));
    }

    /**
     * 构造一份带单个端口选择声明的定义。
     *
     * @param selection 端口选择声明
     * @return 智能体定义
     */
    private static AgentSpec specWithPortSelection(PortSelection selection) {
        return specWithPortSelections(selection);
    }

    /**
     * 构造一份带多个端口选择声明的定义。
     *
     * @param selections 端口选择声明
     * @return 智能体定义
     */
    private static AgentSpec specWithPortSelections(PortSelection... selections) {
        IntegrationSpec integration = new IntegrationSpec(
                "mcp-primary", "mcp", "https://mcp.example.com", Boolean.TRUE, Map.of(),
                List.of(selections));
        return specWithIntegrations(List.of(integration));
    }

    /**
     * 构造一份不含端口选择声明的定义。
     *
     * @return 智能体定义
     */
    private static AgentSpec specWithoutPortSelection() {
        IntegrationSpec integration = new IntegrationSpec(
                "mcp-primary", "mcp", "https://mcp.example.com", Boolean.TRUE, Map.of());
        return specWithIntegrations(List.of(integration));
    }

    /**
     * 构造一份带集成声明的智能体定义。
     *
     * @param integrations 集成声明
     * @return 智能体定义
     */
    private static AgentSpec specWithIntegrations(List<IntegrationSpec> integrations) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent-1", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), null, null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                integrations,
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造一个根上下文。
     *
     * @param spec 定义
     * @return 根上下文
     */
    private static CapabilityContext context(AgentSpec spec) {
        return TestContexts.root(spec);
    }

    /**
     * 构造一个带快照存储的根上下文。
     *
     * @param spec  定义
     * @param store 快照存储
     * @return 根上下文
     */
    private static CapabilityContext contextWithStore(AgentSpec spec, AssemblySnapshotStore store) {
        return TestContexts.root(spec, new TestContexts.NoopAudit(), store);
    }

    /** 记录成功快照的快照存储替身。 */
    private static final class RecordingSnapshotStore implements AssemblySnapshotStore {

        /** 已保存的成功快照。 */
        private final List<AssemblySnapshot> saved = new ArrayList<>();

        @Override
        public void save(AssemblySnapshot snapshot) {
            saved.add(snapshot);
        }

        @Override
        public void recordFailure(AssemblyFailure failure) {
            // 失败记录不参与本断言
        }

        @Override
        public Optional<AssemblySnapshot> findByAgentId(String agentId) {
            return saved.stream().filter(snapshot -> snapshot.agentId().equals(agentId)).findFirst();
        }
    }
}
