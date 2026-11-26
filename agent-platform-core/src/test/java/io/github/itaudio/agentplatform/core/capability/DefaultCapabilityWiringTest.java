package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillCapability;
import io.github.itaudio.agentplatform.core.registry.CapabilityNotRegisteredException;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 默认能力装配的行为守护。
 *
 * <p>覆盖：注册表为空时的拒绝、已实现能力全部注册、
 * 未实现能力不被注册、清单与 {@link ImplementedCapabilities} 不漂移、
 * 沙箱后端的可用性选择与不可用时的处置、
 * 记忆作用域随租户变化、技能目录不存在时不导致装配失败。
 */
class DefaultCapabilityWiringTest {

    @BeforeAll
    static void registerTestModel() {
        // 框架在装配期解析模型标识 —— 不注册测试模型就没有任何定义能装配成功。
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("注册表为空时拒绝注册默认能力")
    void shouldRejectANullRegistry() {
        assertThatThrownBy(() -> DefaultCapabilityWiring.registerInto(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("能力注册表不能为空");
    }

    @Test
    @DisplayName("默认装配注册了本仓库已实现的全部能力")
    void shouldRegisterEveryImplementedCapability() {
        DefaultCapabilityRegistry registry = newRegistry();

        assertThat(registeredIds(registry))
                .as("默认装配必须覆盖 ImplementedCapabilities 列出的全部已实现能力")
                .containsExactlyInAnyOrderElementsOf(ImplementedCapabilities.byCapabilityId().keySet());
    }

    @Test
    @DisplayName("默认装配的清单与已实现清单不允许漂移")
    void theDefaultListMustNotDriftFromTheImplementedList() {
        Set<String> declared = DefaultCapabilityWiring.DEFAULT_CAPABILITY_IDS;
        Set<String> implemented = ImplementedCapabilities.byCapabilityId().keySet();

        assertThat(declared)
                .as("默认装配清单与已实现清单必须逐项一致；"
                        + "新增能力实现时必须同步 DefaultCapabilityWiring.DEFAULT_CAPABILITY_IDS")
                .isEqualTo(implemented);
    }

    @Test
    @DisplayName("尚无实现的两项能力不被注册，声明它们仍得到诚实的未注册错误")
    void shouldNotRegisterTheCapabilitiesWithoutImplementation() {
        DefaultCapabilityRegistry registry = newRegistry();

        assertThat(registeredIds(registry))
                .as("rag.ontology 与 toolsearch 本仓库尚无实现，不得被默认装配注册")
                .doesNotContain("rag.ontology", "toolsearch");

        AgentSpec spec = spec("rag.ontology");
        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .isInstanceOf(CapabilityNotRegisteredException.class)
                .hasMessageContaining("rag.ontology");
    }

    @Test
    @DisplayName("声明了已实现能力的定义在默认装配下可以完成装配")
    void shouldAssembleASpecThatDeclaresImplementedCapabilities() {
        DefaultCapabilityRegistry registry = newRegistry();
        AgentSpec spec = spec("memory.shortterm", "memory.working", "rag.generic", "tracing");

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.capabilities())
                .as("默认装配下，脚手架预置的能力必须真的被装配")
                .hasSize(4);
    }

    @Test
    @DisplayName("沙箱后端在容器可用时选中容器化后端")
    void shouldSelectTheContainerBackendWhenDockerIsAvailable() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend(
                        () -> selection("container", new StubBackend("container", true)));

        assertThat(selection.backendId()).isEqualTo("container");
        assertThat(selection.available()).isTrue();
    }

    @Test
    @DisplayName("沙箱后端在容器不可用时选中编排集群后端")
    void shouldSelectTheKubernetesBackendWhenOnlyKubectlIsAvailable() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend(
                        () -> selection("kubernetes", new StubBackend("kubernetes", true)));

        assertThat(selection.backendId()).isEqualTo("kubernetes");
        assertThat(selection.available()).isTrue();
    }

    @Test
    @DisplayName("默认探测的结论必须与 docker daemon 的真实可达性一致")
    void defaultProbeMustAgreeWithTheRealDockerDaemonReachability() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend();

        if (dockerDaemonIsReachable()) {
            // daemon 真的可达 —— 探测必须选中容器化后端。
            // 【修复记录】本用例此前无条件断言「不得选中 container」，
            // 那是把「本机 daemon 未启动」当成了恒定前提。
            // Docker 一旦真的启动，探测选出 container 是<b>正确</b>行为，
            // 断言却仍然要求它不是 container —— 用例与实现的契约在环境变化后失配。
            assertThat(selection.backendId())
                    .as("docker daemon 真实可达时，探测必须选中容器化后端 —— "
                            + "否则真实可用���后端会被白白丢弃")
                    .isEqualTo("container");
            assertThat(selection.available()).isTrue();
            return;
        }

        assertThat(selection.backendId())
                .as("docker 可执行文件存在但 daemon 不可达时，"
                        + "不得声称容器化后端可用 —— 那会让失败推迟到真实业务处理中")
                .isNotEqualTo("container");
    }

    /**
     * 判断 docker daemon 是否真的可达。
     *
     * <p><b>为什么自己探测而不用生产探测</b>：本用例要断言的正是
     * 「生产探测的结论 == 真实环境的状态」。若用生产探测本身作为事实来源，
     * 等于拿被测对象证明自己，断言恒真、失去意义。
     *
     * @return daemon 可达时返回 {@code true}
     */
    private static boolean dockerDaemonIsReachable() {
        try {
            Process process = new ProcessBuilder("docker", "version", "--format", "{{.Server.Version}}")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException exception) {
            // docker 可执行文件不存在 —— daemon 必然不可达。
            return false;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    @DisplayName("默认探测在两个后端都不可用时给出可定位的诊断且区分「缺失」与「不可达」")
    void defaultProbeMustGiveAnActionableReasonWhenNoBackendIsUsable() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend();

        if (selection.available()) {
            // 本机确实有可用的沙箱后端 —— 该断言在本机不适用（不是缺陷）。
            return;
        }
        assertThat(selection.unavailableReason())
                .as("诊断必须指明每个后端为什么不可用")
                .contains("沙箱后端在当前环境均不可用")
                .contains("docker")
                .contains("kubectl");
        assertThat(selection.unavailableReason())
                .as("必须区分「可执行文件缺失」与「存在但服务不可达」——"
                        + "两者的处置动作完全不同（装 CLI vs 起服务）")
                .containsPattern("可执行文件(存在|需要).*(daemon 不可达|集群不可达)|"
                        + "未在 PATH 中找到");
    }

    @Test
    @DisplayName("两个后端都不可用时，声明了沙箱的定义在装配期失败且消息可定位")
    void shouldFailAtAssemblyWhenNoSandboxBackendIsAvailable() {
        DefaultCapabilityRegistry registry = newRegistryWithUnavailableSandbox();
        AgentSpec spec = spec("sandbox");

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .as("两个后端都不可用时不得静默回退，必须在装配期失败")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("沙箱后端")
                .hasMessageContaining(DefaultCapabilityWiring.UNAVAILABLE_BACKEND_ID);
    }

    @Test
    @DisplayName("两个后端都不可用时，未声明沙箱的定义装配不受影响")
    void shouldNotAffectSpecsThatDoNotDeclareSandbox() {
        DefaultCapabilityRegistry registry = newRegistryWithUnavailableSandbox();
        AgentSpec spec = spec("memory.shortterm", "tracing");

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        assertThat(assembly.capabilities())
                .as("未声明沙箱能力的定义必须不受沙箱后端不可用的影响")
                .hasSize(2);
    }

    @Test
    @DisplayName("记忆作用域随当前租户变化，跨租户互不可见")
    void theMemoryScopeMustFollowTheCurrentTenant() {
        MutableTenantResolver tenantResolver = new MutableTenantResolver("tenant-a");
        DefaultCapabilityRegistry registry = newRegistryWithOptions(
                new DefaultCapabilityWiringOptions(
                        "src/main/resources/skills",
                        "owner-1",
                        tenantResolver,
                        () -> selection("container", new StubBackend("container", true))));
        AgentSpec spec = spec("memory.longterm");
        CapabilityAssembly assembly = registry.assemble(spec, context(spec));
        LongTermMemoryCapability longTerm =
                (LongTermMemoryCapability) assembly.capabilities().get(0);

        MemoryRecord first = longTerm.store().remember("租户 A 的记忆");
        tenantResolver.tenantId = "tenant-b";
        MemoryRecord second = longTerm.store().remember("租户 B 的记忆");

        assertThat(first.tenantId()).isEqualTo("tenant-a");
        assertThat(second.tenantId())
                .as("作用域必须在每次读写时重新解析，不能在构造时固化为常量")
                .isEqualTo("tenant-b");
        assertThat(longTerm.store().search("租户", 10))
                .as("切换租户后不得读到上一个租户的记忆")
                .extracting(MemoryRecord::content)
                .containsExactly("租户 B 的记忆");
    }

    @Test
    @DisplayName("技能目录不存在时装配成功且可用技能集为空")
    void shouldAssembleSuccessfullyWhenTheSkillsDirectoryIsAbsent(@TempDir Path tempDir) {
        String absentRoot = tempDir.resolve("no-such-skills").toString();
        DefaultCapabilityRegistry registry = newRegistryWithOptions(
                new DefaultCapabilityWiringOptions(
                        absentRoot,
                        "owner-1",
                        new FixedTenant("tenant-1"),
                        () -> selection("container", new StubBackend("container", true))));
        AgentSpec spec = spec("skills");

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        SkillCapability skills = (SkillCapability) assembly.capabilities().get(0);
        assertThat(skills.availableSkills())
                .as("技能目录不存在是可容忍的 —— 可用技能集为空，不是装配失败")
                .isEmpty();
    }

    @Test
    @DisplayName("技能目录存在时技能被加载到可用技能集")
    void shouldLoadSkillsWhenTheDirectoryExists(@TempDir Path tempDir) throws Exception {
        Path skillsRoot = tempDir.resolve("skills");
        Path skillDirectory = skillsRoot.resolve("demo-skill");
        Files.createDirectories(skillDirectory);
        Files.writeString(
                skillDirectory.resolve("SKILL.md"),
                """
                ---
                name: 演示技能
                description: 用于验证默认装配能加载到本地技能
                ---
                技能正文。
                """,
                StandardCharsets.UTF_8);

        DefaultCapabilityRegistry registry = newRegistryWithOptions(
                new DefaultCapabilityWiringOptions(
                        skillsRoot.toString(),
                        "owner-1",
                        new FixedTenant("tenant-1"),
                        () -> selection("container", new StubBackend("container", true))));
        AgentSpec spec = specWithSources("FILE");

        CapabilityAssembly assembly = registry.assemble(spec, context(spec));

        SkillCapability skills = (SkillCapability) assembly.capabilities().get(0);
        assertThat(skills.availableSkills())
                .as("技能目录存在时，默认装配必须真的加载到技能")
                .extracting(descriptor -> descriptor.id())
                .contains("demo-skill");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一个注册了默认能力的注册表。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry newRegistry() {
        return newRegistryWithOptions(DefaultCapabilityWiringOptions.defaults());
    }

    /**
     * 以给定选项构造注册表。
     *
     * @param options 部署选项
     * @return 注册表
     */
    private static DefaultCapabilityRegistry newRegistryWithOptions(
            DefaultCapabilityWiringOptions options) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(registry, options);
        return registry;
    }

    /**
     * 构造一个沙箱后端不可用的注册表。
     *
     * @return 注册表
     */
    private static DefaultCapabilityRegistry newRegistryWithUnavailableSandbox() {
        return newRegistryWithOptions(new DefaultCapabilityWiringOptions(
                "src/main/resources/skills",
                "owner-1",
                new FixedTenant("tenant-1"),
                () -> new DefaultCapabilityWiring.SandboxBackendSelection(
                        DefaultCapabilityWiring.UNAVAILABLE_BACKEND_ID,
                        new StubBackend(
                                DefaultCapabilityWiring.UNAVAILABLE_BACKEND_ID, false),
                        "测试环境未提供任何可用的沙箱后端")));
    }

    /**
     * 读取注册表里已注册的能力标识。
     *
     * @param registry 注册表
     * @return 能力标识集合
     */
    private static Set<String> registeredIds(DefaultCapabilityRegistry registry) {
        return registry.registeredCapabilityIds();
    }

    /**
     * 构造只声明指定能力的定义。
     *
     * <p><b>为什么直接构造而不是走 YAML</b>：本测试要断言的是
     * 「默认装配注册了什么能力」，而不是 YAML 解析 ——
     * 走 YAML 会把「定义格式是否合法」混进来，让失败原因变得二义。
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
                new Metadata("demo-agent", "1.0.0", "默认能力装配的验证用智能体", "platform-team"),
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "你是一个演示助手。",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造声明了技能来源的定义。
     *
     * @param sourceIds 技能来源标识
     * @return 定义
     */
    private static AgentSpec specWithSources(String... sourceIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        capabilities.add(new CapabilitySpec(
                "skills", Map.of("source", List.of(sourceIds))));
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("demo-agent", "1.0.0", "默认能力装配的验证用智能体", "platform-team"),
                new ModelSpec("openai", "gpt-4o", Map.of()),
                "你是一个演示助手。",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                SessionPolicy.defaults());
    }

    /**
     * 构造能力上下文。
     *
     * @param spec 定义
     * @return 上下文
     */
    private static CapabilityContext context(AgentSpec spec) {
        return new Context(spec, new ArrayList<>());
    }

    /**
     * 构造后端选择结果。
     *
     * @param backendId 后端标识
     * @param backend   后端实现
     * @return 选择结果
     */
    private static DefaultCapabilityWiring.SandboxBackendSelection selection(
            String backendId, SandboxBackend backend) {
        return new DefaultCapabilityWiring.SandboxBackendSelection(backendId, backend, "");
    }

    /** 可变的租户解析器 —— 用于验证作用域随租户变化。 */
    private static final class MutableTenantResolver implements TenantResolver {

        /** 当前租户标识。 */
        private String tenantId;

        MutableTenantResolver(String tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public String currentTenant() {
            return tenantId;
        }
    }

    /** 固定租户解析器。 */
    private static final class FixedTenant implements TenantResolver {

        /** 租户标识。 */
        private final String tenantId;

        FixedTenant(String tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public String currentTenant() {
            return tenantId;
        }
    }

    /** 沙箱后端替身 —— 只回答标识与可用性。 */
    private static final class StubBackend implements SandboxBackend {

        /** 后端标识。 */
        private final String id;

        /** 可用性。 */
        private final boolean available;

        StubBackend(String id, boolean available) {
            this.id = id;
            this.available = available;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public SandboxInstance create(
                SandboxIsolationKey key, String image, SandboxPolicy policy) {
            throw new UnsupportedOperationException("测试替身不创建沙箱");
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            throw new UnsupportedOperationException("测试替身不执行命令");
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
            throw new UnsupportedOperationException("测试替身不回收沙箱");
        }

        @Override
        public List<String> listFiles(SandboxIsolationKey key) {
            throw new UnsupportedOperationException("测试替身不列举文件");
        }

        @Override
        public byte[] readFile(SandboxIsolationKey key, String filePath) {
            throw new UnsupportedOperationException("测试替身不读取文件");
        }

        @Override
        public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
            throw new UnsupportedOperationException("测试替身不投递产物");
        }
    }

    /** 测试用的能力上下文实现。 */
    private static final class Context implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 共享片段列表。 */
        private final List<PromptFragment> shared;

        Context(AgentSpec spec, List<PromptFragment> shared) {
            this.spec = spec;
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
            return (action, detail) -> { };
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return AssemblySnapshotStore.noop();
        }

        @Override
        public String capabilityId() {
            return null;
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
        public CapabilityContext child(String capabilityId) {
            return new Context(spec, shared);
        }
    }
}
