package io.github.itaudio.agentplatform.adapter.sandbox.kubernetes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 编排集群沙箱后端的清单构造行为守护（5.12）。
 *
 * <p><b>为什么断言 Pod 清单而不是真起集群</b>（环境约束）：
 * 本机无 Kubernetes 集群；但「资源限制与执行超时是否真实落到集群」
 * 可以在<b>清单层</b>验证 —— 那正是它们生效的落点。
 */
class KubernetesSandboxBackendTest {

    /** 构造一份策略。 */
    private static SandboxPolicy policy() {
        return policy(SandboxPolicy.Isolation.CONTAINER);
    }

    /** 以指定隔离模式构造一份策略。 */
    private static SandboxPolicy policy(SandboxPolicy.Isolation isolation) {
        return new SandboxPolicy(
                1.5d,
                768,
                1536,
                90,
                0,
                isolation,
                Set.of("registry.example.com/team/app:1.0"),
                SandboxPolicy.LeaseWaitPolicy.WAIT,
                5,
                Set.of("/artifacts"));
    }

    /** 记录命令与标准输入的假调用器。 */
    private static final class RecordingRunner extends CommandLineRunner {

        /** 记录的命令列表。 */
        private final List<List<String>> commands = new ArrayList<>();

        /** 记录的标准输入。 */
        private final List<String> stdins = new ArrayList<>();

        /** 预设的执行结果。 */
        private CommandLineRunner.Result result =
                new CommandLineRunner.Result(0, "pod/created", false);

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            return result;
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            stdins.add(stdin);
            return result;
        }

        /** 返回最近一次的标准输入。 */
        String lastStdin() {
            return stdins.get(stdins.size() - 1);
        }
    }

    @Test
    @DisplayName("5.12 资源限制与执行超时真实落到 Pod 清单")
    void resourceLimitsAreTranslatedIntoThePodManifest() {
        RecordingRunner runner = new RecordingRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);

        backend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy());

        String manifest = runner.lastStdin();
        assertThat(manifest)
                .as("CPU 上限必须落到 resources.limits.cpu")
                .contains("cpu: \"1.5\"");
        assertThat(manifest)
                .as("内存上限必须落到 resources.limits.memory")
                .contains("memory: \"768Mi\"");
        assertThat(manifest)
                .as("临时存储上限必须落到 resources.limits.ephemeral-storage")
                .contains("ephemeral-storage: \"1536Mi\"");
        assertThat(manifest)
                .as("执行超时必须落到 activeDeadlineSeconds")
                .contains("activeDeadlineSeconds: 90");
    }

    @Test
    @DisplayName("5.11 Pod 名与标签含会话维度 —— 会话隔离的结构性来源")
    void podNameAndLabelsCarryTheSessionDimension() {
        RecordingRunner runner = new RecordingRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);

        backend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy());

        String manifest = runner.lastStdin();
        assertThat(manifest)
                .as("Pod 名必须含会话与沙箱两个维度")
                .contains("agent-sandbox-session-1-sandbox-1");
        assertThat(manifest)
                .as("标签必须含会话维度")
                .contains("session: session-1");
    }

    @Test
    @DisplayName("5.10 隔离模式真实改变 Pod 清单 —— CONTAINER 挂工作卷，PROCESS 不挂")
    void isolationModeChangesThePodManifest() {
        // 这是 isolation 配置在编排集群侧的**行为落点** ——
        // 只断言策略对象上的字段值，证明不了清单真的按隔离模式分叉。
        RecordingRunner containerRunner = new RecordingRunner();
        KubernetesSandboxBackend containerBackend =
                new KubernetesSandboxBackend(containerRunner, "kubectl", "agent-sandbox", () -> true);
        containerBackend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy(SandboxPolicy.Isolation.CONTAINER));

        RecordingRunner processRunner = new RecordingRunner();
        KubernetesSandboxBackend processBackend =
                new KubernetesSandboxBackend(processRunner, "kubectl", "agent-sandbox", () -> true);
        processBackend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy(SandboxPolicy.Isolation.PROCESS));

        String containerManifest = containerRunner.lastStdin();
        String processManifest = processRunner.lastStdin();

        assertThat(containerManifest)
                .as("CONTAINER 隔离必须挂载专属的 emptyDir 工作卷")
                .contains("volumeMounts:")
                .contains("mountPath: /workspace")
                .contains("emptyDir:");
        assertThat(processManifest)
                .as("PROCESS 隔离不得挂工作卷 —— 工作区落在容器自身的可写层")
                .doesNotContain("volumeMounts:")
                .doesNotContain("emptyDir:");
        assertThat(processManifest)
                .as("两种隔离模式生成的 Pod 清单必须不同")
                .isNotEqualTo(containerManifest);
    }

    @Test
    @DisplayName("5.12 执行落到 kubectl exec")
    void executionGoesThroughKubectlExec() {
        RecordingRunner runner = new RecordingRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        backend.execute(key, "echo hello");

        assertThat(runner.commands.get(runner.commands.size() - 1))
                .as("执行必须落到 kubectl exec")
                .contains("exec");
    }

    @Test
    @DisplayName("5.11 回收删除工作负载")
    void destroyDeletesTheWorkload() {
        RecordingRunner runner = new RecordingRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        backend.destroy(key);

        assertThat(runner.commands.get(runner.commands.size() - 1))
                .as("回收必须删除工作负载")
                .contains("delete");
    }

    @Test
    @DisplayName("5.11 路径穿越被拒绝")
    void pathTraversalIsRejected() {
        RecordingRunner runner = new RecordingRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        assertThatThrownBy(() -> backend.readFile(key, "../../other-session/secret.txt"))
                .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                .hasMessageContaining("逃逸");
    }

    @Test
    @DisplayName("5.12 可用性由探测器决定 —— 无集群时后端不可用")
    void availabilityIsDelegatedToTheProbe() {
        RecordingRunner runner = new RecordingRunner();

        assertThat(new KubernetesSandboxBackend(runner, "kubectl", "ns", () -> true).available()).isTrue();
        assertThat(new KubernetesSandboxBackend(runner, "kubectl", "ns", () -> false).available())
                .as("部署环境无集群时该后端必须报告不可用")
                .isFalse();
    }

    @Test
    @DisplayName("非法参数被拒绝")
    void invalidArgumentsAreRejected() {
        RecordingRunner runner = new RecordingRunner();

        assertThatThrownBy(() -> new KubernetesSandboxBackend(runner, "  ", "ns", () -> true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KubernetesSandboxBackend(runner, "kubectl", " ", () -> true))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
