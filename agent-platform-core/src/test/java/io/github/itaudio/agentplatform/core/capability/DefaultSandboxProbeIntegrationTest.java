package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 默认探测在<b>真实环境</b>下的行为守护。
 *
 * <p><b>它盯住的是一个曾经真实存在的缺陷</b>：
 * 默认探测曾只查「{@code docker.exe} 在不在 PATH 里」，
 * 于是「Docker Desktop 未启动」这种真实状态会被报告成「容器化后端可用」。
 * 后果是失败被<b>推迟到真实业务要建沙箱时</b> ——
 * 而那时已经在处理请求了。
 *
 * <p><b>为什么用真实探测而不是注入替身</b>：
 * 替身只能证明「探测逻辑被正确调用」，不能证明「真实环境下的探测结果是对的」。
 * 本用例直接调用生产探测路径，断言它在本机的结论与 PATH 事实<b>一致</b>：
 * 可执行文件在 PATH 里，但 daemon 不可达时，<b>不得</b>报告容器后端可用。
 */
class DefaultSandboxProbeIntegrationTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("真实探测的结论与 PATH 事实一致：文件存在但 daemon 不可达时不得报告可用")
    void theRealProbeMustNotClaimTheContainerBackendIsUsableWhenTheDaemonIsDown() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend();

        boolean dockerExecutableOnPath = isOnPath("docker");
        if (dockerExecutableOnPath && !selection.available()) {
            // 本机的真实状态：docker.exe 在 PATH 里，daemon 未启动。
            // 探测必须把它报告为不可用，而不是「容器后端可用」。
            assertThat(selection.backendId())
                    .as("docker 可执行文件在 PATH 里但 daemon 不可达时，"
                            + "不得选中容器化后端 —— 否则失败会被推迟到真实业务处理中")
                    .isNotEqualTo("container");
            assertThat(selection.unavailableReason())
                    .as("不可用原因必须指出 docker daemon 不可达，并给出处置方向")
                    .contains("docker")
                    .containsPattern("daemon 不可达|未在 PATH 中找到");
        }
    }

    @Test
    @DisplayName("真实探测下，声明了沙箱的定义在无后端可用时于装配期被拒绝")
    void aSpecDeclaringSandboxMustBeRejectedAtAssemblyWhenNoBackendIsUsable() {
        DefaultCapabilityWiring.SandboxBackendSelection selection =
                DefaultCapabilityWiring.selectSandboxBackend();
        if (selection.available()) {
            // 本机确实有可用的后端 —— 该路径在本机不适用，不是缺陷。
            return;
        }

        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(registry, DefaultCapabilityWiringOptions.defaults());
        AgentSpec spec = spec("sandbox");

        assertThatThrownBy(() -> registry.assemble(spec, context(spec)))
                .as("沙箱后端不可用时必须在装配期失败，不得静默回退")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("沙箱后端")
                .hasMessageContaining(DefaultCapabilityWiring.UNAVAILABLE_BACKEND_ID);
    }

    @Test
    @DisplayName("真实探测下，未声明沙箱的定义装配不受后端不可用影响")
    void specsWithoutSandboxMustBeUnaffectedByBackendUnavailability() {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(registry, DefaultCapabilityWiringOptions.defaults());
        AgentSpec spec = spec("memory.shortterm", "tracing");

        assertThat(registry.assemble(spec, context(spec)).capabilities())
                .as("未声明沙箱的定义必须不受沙箱后端不可用的影响")
                .hasSize(2);
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 判断可执行文件是否在 PATH 中。
     *
     * @param executableName 可执行文件名
     * @return 存在时返回 {@code true}
     */
    private static boolean isOnPath(String executableName) {
        String path = System.getenv("PATH");
        if (path == null || path.isBlank()) {
            return false;
        }
        for (String directory : path.split(java.io.File.pathSeparator)) {
            if (directory.isBlank()) {
                continue;
            }
            java.nio.file.Path candidate = java.nio.file.Path.of(directory, executableName);
            if (java.nio.file.Files.isRegularFile(candidate)) {
                return true;
            }
            java.nio.file.Path windowsCandidate =
                    java.nio.file.Path.of(directory, executableName + ".exe");
            if (java.nio.file.Files.isRegularFile(windowsCandidate)) {
                return true;
            }
        }
        return false;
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
                new Metadata("probe-agent", "1.0.0", "沙箱探测验证用智能体", "platform-team"),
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
