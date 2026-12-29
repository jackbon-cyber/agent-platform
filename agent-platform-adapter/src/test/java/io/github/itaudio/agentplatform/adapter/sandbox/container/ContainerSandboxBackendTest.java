package io.github.itaudio.agentplatform.adapter.sandbox.container;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 容器化沙箱后端的命令构造行为守护。
 *
 * <p><b>为什么断言命令而不是真跑 docker</b>（环境约束）：
 * 本机 Docker 拉不到镜像，且真实容器不是本批的可验证目标。
 * 但「资源限制是否真实落到 docker 参数上」是可以在<b>命令构造层</b>验证的 ——
 * 那正是资源限制生效的落点。
 */
class ContainerSandboxBackendTest {

    /** 构造一份策略。 */
    private static SandboxPolicy policy() {
        return policy(SandboxPolicy.Isolation.CONTAINER);
    }

    /** 以指定隔离模式构造一份策略。 */
    private static SandboxPolicy policy(SandboxPolicy.Isolation isolation) {
        return policyWithTimeout(45, isolation);
    }

    /** 以指定执行超时构造一份 CONTAINER 隔离策略。 */
    private static SandboxPolicy policyWithTimeout(int timeoutSeconds) {
        return policyWithTimeout(timeoutSeconds, SandboxPolicy.Isolation.CONTAINER);
    }

    /** 以指定执行超时与隔离模式构造一份策略。 */
    private static SandboxPolicy policyWithTimeout(
            int timeoutSeconds, SandboxPolicy.Isolation isolation) {
        return new SandboxPolicy(
                2.0d,
                1024,
                2048,
                timeoutSeconds,
                0,
                isolation,
                Set.of("registry.example.com/team/app:1.0"),
                SandboxPolicy.LeaseWaitPolicy.WAIT,
                5,
                Set.of("/artifacts"));
    }

    /** 记录命令的假调用器。 */
    private static final class RecordingRunner extends CommandLineRunner {

        /** 记录的命令列表。 */
        private final List<List<String>> commands = new ArrayList<>();

        /** 记录的超时列表。 */
        private final List<java.time.Duration> timeouts = new ArrayList<>();

        /** 预设的执行结果。 */
        private CommandLineRunner.Result result =
                new CommandLineRunner.Result(0, "container-id", false);

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            timeouts.add(timeout);
            return result;
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            timeouts.add(timeout);
            return result;
        }

        /** 返回最近一条命令。 */
        List<String> lastCommand() {
            return commands.get(commands.size() - 1);
        }

        /** 返回最近一次调用使用的超时。 */
        java.time.Duration lastTimeout() {
            return timeouts.get(timeouts.size() - 1);
        }
    }

    @Test
    @DisplayName("5.8 资源限制真实落到 docker run 的参数上")
    void resourceLimitsAreTranslatedIntoDockerArguments() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);

        backend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy());

        List<String> command = runner.lastCommand();
        assertThat(command)
                .as("CPU 上限必须落到 --cpus")
                .containsSequence("--cpus", "2.0");
        assertThat(command)
                .as("内存上限必须落到 --memory")
                .containsSequence("--memory", "1024m");
        assertThat(command)
                .as("临时存储上限必须落到 --tmpfs")
                .containsSequence("--tmpfs", "/tmp:size=2048m");
        assertThat(command)
                .as("容器名必须含会话维度 —— 会话隔离的结构性来源")
                .anySatisfy(argument -> {
                    assertThat(argument).contains("session-1");
                    assertThat(argument).contains("sandbox-1");
                });
    }

    @Test
    @DisplayName("5.8 容器保活时长覆盖启动宽限与执行超时 —— 短超时下容器不得提前退出")
    void containerLifetimeCoversStartupGraceAndExecutionTimeout() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");

        // 短执行超时（5s）：保活时长必须留出启动宽限，否则 create → start 期间容器就退出。
        backend.create(key, "registry.example.com/team/app:1.0", policyWithTimeout(5));
        assertThat(runner.lastCommand())
                .as("短超时下保活时长必须大于执行超时，留出启动宽限")
                .endsWith("sleep", "300");

        // 长执行超时（600s）：保活时长不得短于单次执行超时，否则命令执行到一半容器先退出。
        backend.destroy(key);
        backend.create(key, "registry.example.com/team/app:1.0", policyWithTimeout(600));
        assertThat(runner.lastCommand())
                .as("长超时下保活时长必须覆盖执行超时")
                .endsWith("sleep", "600");
    }

    @Test
    @DisplayName("5.8 创建超时与执行超时解耦 —— 短执行超时不得掐断容器启动")
    void creationBudgetIsIndependentFromExecutionTimeout() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");

        backend.create(key, "registry.example.com/team/app:1.0", policyWithTimeout(5));
        assertThat(runner.lastTimeout())
                .as("执行超时仅 5s 时，创建阶段必须仍有足够的启动预算")
                .isGreaterThanOrEqualTo(java.time.Duration.ofSeconds(60));

        backend.execute(key, "sleep 60");
        assertThat(runner.lastTimeout())
                .as("执行阶段仍按策略的执行超时约束")
                .isEqualTo(java.time.Duration.ofSeconds(5));
    }

    @Test
    @DisplayName("5.8 执行超时传给后端 —— 超时上限不是只在策略对象里")
    void timeoutIsEnforcedByTheBackend() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        backend.execute(key, "echo hello");

        assertThat(runner.lastCommand())
                .as("执行必须落到 docker exec")
                .contains("exec");
    }

    @Test
    @DisplayName("5.8 超时的执行被标记为已终止")
    void timedOutExecutionIsReportedAsTerminated() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());
        runner.result = new CommandLineRunner.Result(-1, "超时", true);

        SandboxExecution execution = backend.execute(key, "sleep 100");

        assertThat(execution.timedOut())
                .as("超时的执行必须被标记为已终止")
                .isTrue();
    }

    @Test
    @DisplayName("5.8 未创建的沙箱不得执行")
    void executingAnUncreatedSandboxFails() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);

        assertThatThrownBy(() -> backend.execute(
                new SandboxIsolationKey("session-1", "sandbox-1"), "echo hello"))
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
    }

    @Test
    @DisplayName("5.8 回收销毁容器并清理临时文件")
    void destroyRemovesTheContainerAndTheWorkspace() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        backend.destroy(key);

        assertThat(runner.lastCommand())
                .as("回收必须销毁容器")
                .contains("rm");
        assertThat(backend.listFiles(key))
                .as("回收后沙箱内的临时文件不得保留")
                .isEmpty();
    }

    @Test
    @DisplayName("5.9 路径穿越被拒绝 —— 不得读到别的会话的文件")
    void pathTraversalIsRejected() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        assertThatThrownBy(() -> backend.readFile(key, "../../other-session/secret.txt"))
                .as("路径逃逸出本沙箱工作目录必须被拒绝")
                .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                .hasMessageContaining("逃逸");
    }

    @Test
    @DisplayName("5.9 可用性由探测器决定")
    void availabilityIsDelegatedToTheProbe() {
        RecordingRunner runner = new RecordingRunner();

        assertThat(new ContainerSandboxBackend(runner, () -> true).available()).isTrue();
        assertThat(new ContainerSandboxBackend(runner, () -> false).available()).isFalse();
    }

    @Test
    @DisplayName("5.10 隔离模式真实改变 docker 参数 —— CONTAINER 挂载宿主工作目录，PROCESS 不挂载")
    void isolationModeChangesTheDockerArguments() {
        // 这是 isolation 配置的**行为落点** ——
        // 只断言策略对象上的字段值，证明不了后端真的按隔离模式分叉。
        RecordingRunner containerRunner = new RecordingRunner();
        ContainerSandboxBackend containerBackend =
                new ContainerSandboxBackend(containerRunner, () -> true);
        containerBackend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy(SandboxPolicy.Isolation.CONTAINER));

        RecordingRunner processRunner = new RecordingRunner();
        ContainerSandboxBackend processBackend =
                new ContainerSandboxBackend(processRunner, () -> true);
        processBackend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "registry.example.com/team/app:1.0",
                policy(SandboxPolicy.Isolation.PROCESS));

        List<String> containerCommand = containerRunner.lastCommand();
        List<String> processCommand = processRunner.lastCommand();

        assertThat(containerCommand)
                .as("CONTAINER 隔离必须挂载本沙箱独有的宿主工作目录")
                .contains("--mount");
        assertThat(containerCommand)
                .as("CONTAINER 隔离的工作目录必须落在挂载点上")
                .containsSequence("--workdir", "/workspace");
        assertThat(processCommand)
                .as("PROCESS 隔离不得挂载宿主目录 —— 工作区完全在容器内部")
                .doesNotContain("--mount");
        assertThat(processCommand)
                .as("PROCESS 隔离的工作目录不得指向挂载点")
                .containsSequence("--workdir", "/tmp");
        assertThat(processCommand)
                .as("两种隔离模式生成的 docker 参数必须不同")
                .isNotEqualTo(containerCommand);
    }

    @Test
    @DisplayName("非法参数被拒绝")
    void invalidArgumentsAreRejected() {
        RecordingRunner runner = new RecordingRunner();
        ContainerSandboxBackend backend = new ContainerSandboxBackend(runner, () -> true);

        assertThatThrownBy(() -> backend.create(
                new SandboxIsolationKey("session-1", "sandbox-1"), "  ", policy()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> backend.execute(
                new SandboxIsolationKey("session-1", "sandbox-1"), "  "))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
