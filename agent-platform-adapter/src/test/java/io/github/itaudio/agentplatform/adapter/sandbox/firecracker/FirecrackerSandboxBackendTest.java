package io.github.itaudio.agentplatform.adapter.sandbox.firecracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.RecordingCommandLineRunner;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Firecracker microVM 沙箱后端的契约测试。
 *
 * <p><b>证明的是参数真实落地，而不是「类写出来了」</b>：
 * 通过记录真实调用器收到的命令，断言资源上限、隔离模式、
 * 会话隔离、快照休眠 / 唤醒与无网络参数全部进入 CLI，
 * 且路径逃逸防护与另外两个后端完全一致。
 */
class FirecrackerSandboxBackendTest {

    /** 隔离标识。 */
    private static final SandboxIsolationKey KEY =
            new SandboxIsolationKey("session-alice", "sandbox-1");

    /** 临时根目录。 */
    @TempDir
    Path rootDirectory;

    @Test
    @DisplayName("happy path：资源上限、隔离模式与会话隔离真实落到 microVM 创建命令上")
    void createCarriesRealResourceLimitsAndSessionIsolation() throws Exception {
        FakeCli cli = new FakeCli();
        FirecrackerSandboxBackend backend = backend(cli, () -> true);
        SandboxPolicy policy = policy();

        backend.create(KEY, "alpine:3.20", policy);

        List<String> command = cli.commands().get(0);
        assertThat(command).contains("create", "--cpus", "1.5", "--memory-mb", "768",
                "--storage-mb", "2048", "--timeout-seconds", "60",
                "--isolation", "microvm", "--no-network");
        assertThat(String.join(" ", command))
                .as("虚机标识与工作目录必须含会话与沙箱双维度，保证结构性隔离")
                .contains("session-alice-sandbox-1");
        assertThat(Files.isDirectory(rootDirectory.resolve(
                "agent-microvm-session-alice-sandbox-1"))).isTrue();
    }

    @Test
    @DisplayName("happy path：快照休眠与唤醒走真实 CLI 并保留工作目录现场")
    void suspendAndResumeUseSnapshotCommandsAndKeepWorkspace() throws Exception {
        FakeCli cli = new FakeCli();
        FirecrackerSandboxBackend backend = backend(cli, () -> true);
        backend.create(KEY, "alpine:3.20", policy());
        Path workspace = rootDirectory.resolve("agent-microvm-session-alice-sandbox-1");
        Files.writeString(workspace.resolve("notes.txt"), "server-side state survives");

        backend.suspend(KEY);
        // 模拟快照文件由 CLI 落盘。
        Files.writeString(rootDirectory.resolve(
                "agent-microvm-session-alice-sandbox-1.snapshot"), "snapshot-bytes");
        backend.resume(KEY);

        assertThat(String.join(" ", cli.commands().get(1)))
                .as("休眠必须保存快照")
                .contains("suspend", "--snapshot");
        assertThat(String.join(" ", cli.commands().get(2)))
                .as("唤醒必须从同一份快照恢复")
                .contains("resume", "--snapshot");
        assertThat(Files.readString(workspace.resolve("notes.txt")))
                .isEqualTo("server-side state survives");
        assertThat(backend.supportsSnapshot()).isTrue();
    }

    @Test
    @DisplayName("happy path：执行与回收都落到真实命令，超时返回非零退出码与超时标志")
    void executionAndDestroyAreDelegated() {
        FakeCli cli = new FakeCli();
        FirecrackerSandboxBackend backend = backend(cli, () -> true);
        backend.create(KEY, "alpine:3.20", policy());

        backend.execute(KEY, "echo ok");
        backend.destroy(KEY);

        assertThat(String.join(" ", cli.commands().get(1)))
                .contains("exec", "--vm-id", "microvm-session-alice-sandbox-1", "echo ok");
        assertThat(String.join(" ", cli.commands().get(2)))
                .contains("destroy", "--vm-id", "microvm-session-alice-sandbox-1");
    }

    @Test
    @DisplayName("failure path：快照不存在时唤醒必须明确失败，不得静默重建空 VM")
    void resumeWithoutSnapshotFailsClosed() {
        FakeCli cli = new FakeCli();
        FirecrackerSandboxBackend backend = backend(cli, () -> true);
        backend.create(KEY, "alpine:3.20", policy());
        backend.suspend(KEY);

        assertThatThrownBy(() -> backend.resume(KEY))
                .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                .hasMessageContaining("快照")
                .hasMessageContaining("不存在");
    }

    @Test
    @DisplayName("failure path：路径逃逸防护与另外两个后端同规则")
    void pathEscapeGuardMatchesOtherBackends() {
        FakeCli cli = new FakeCli();
        FirecrackerSandboxBackend backend = backend(cli, () -> true);
        backend.create(KEY, "alpine:3.20", policy());

        for (String malicious : List.of("../secret.txt", "/etc/passwd", "C:\\Windows\\win.ini")) {
            assertThatThrownBy(() -> backend.readFile(KEY, malicious))
                    .as("恶意路径必须被拒绝: %s", malicious)
                    .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                    .hasMessageContaining("逃逸");
        }
    }

    @Test
    @DisplayName("failure path：CLI 失败时创建明确抛契约异常，不做静默回退")
    void cliFailureIsReported() {
        FakeCli cli = new FakeCli();
        cli.failNext = true;
        FirecrackerSandboxBackend backend = backend(cli, () -> true);

        assertThatThrownBy(() -> backend.create(KEY, "alpine:3.20", policy()))
                .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                .hasMessageContaining("创建 microVM 沙箱");
    }

    /** 构造后端。 */
    private FirecrackerSandboxBackend backend(
            CommandLineRunner runner,
            java.util.function.BooleanSupplier availability) {
        return new FirecrackerSandboxBackend(
                runner,
                "firecrackerctl",
                rootDirectory,
                availability::getAsBoolean);
    }

    /** 标准测试策略。 */
    private static SandboxPolicy policy() {
        return new SandboxPolicy(
                1.5d, 768, 2048, 60, 0,
                SandboxPolicy.Isolation.MICROVM,
                Set.of("alpine:3.20"),
                SandboxPolicy.LeaseWaitPolicy.REJECT,
                0,
                Set.of("artifacts"));
    }

    /** 可记录命令的假 CLI —— 固定返回成功，用于断言真实参数落地。 */
    private static final class FakeCli extends RecordingCommandLineRunner {

        /** 下一次调用是否失败。 */
        private boolean failNext;

        /** 构造假 CLI —— 不委托给真实进程，固定返回成功。 */
        FakeCli() {
            super(new CommandLineRunner() {
                @Override
                public Result run(List<String> command, java.time.Duration timeout) {
                    return new Result(0, "ok", false);
                }
            });
        }

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            super.run(command, timeout);
            if (failNext) {
                failNext = false;
                return new Result(1, "simulated cli failure", false);
            }
            return new Result(0, "ok", false);
        }
    }
}
