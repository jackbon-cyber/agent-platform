package io.github.itaudio.agentplatform.adapter.sandbox.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 命令行可用性探测器的行为守护。
 *
 * <p>本类守护的核心命题是：<b>「可执行文件在 PATH 里」不等于「这个 CLI 真的能用」</b>。
 * 真实反例是 Windows 上 Docker Desktop 未启动 ——
 * {@code docker.exe} 一直在，但 daemon 连不上。
 * 只查存在性会让平台在装配期误判后端可用。
 *
 * <p>测试用继承 {@link CommandLineRunner} 的方式记录命令，
 * 以替代真实起 docker / kubectl —— 与该类「刻意不声明为 final」的设计一致。
 */
class CommandLineAvailabilityProbeTest {

    @Test
    @DisplayName("命令成功执行且退出码为零时判定为可用")
    void shouldReportAvailableWhenTheCommandSucceeds() {
        RecordingRunner runner = new RecordingRunner(0, "27.3.1", false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        boolean available = probe.isDockerDaemonReachable("docker");

        assertThat(available).isTrue();
        assertThat(runner.lastCommand)
                .as("必须执行的是问 daemon 版本的只读命令，而不是任何创建资源的命令")
                .containsExactly("docker", "version", "--format", "{{.Server.Version}}");
    }

    @Test
    @DisplayName("daemon 未启动导致退出码非零时判定为不可用")
    void shouldReportUnavailableWhenTheDaemonIsNotRunning() {
        RecordingRunner runner = new RecordingRunner(
                1, "failed to connect to the docker API at npipe:////./pipe/dockerDesktopLinuxEngine",
                false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        assertThat(probe.isDockerDaemonReachable("docker"))
                .as("docker 可执行文件存在但 daemon 不可达，必须判定为不可用")
                .isFalse();
    }

    @Test
    @DisplayName("命令超时判定为不可用，不留孤儿进程")
    void shouldReportUnavailableWhenTheCommandTimesOut() {
        RecordingRunner runner = new RecordingRunner(124, "", true);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        assertThat(probe.isDockerDaemonReachable("docker"))
                .as("探测超时必须判定为不可用，不能让装配一直等下去")
                .isFalse();
    }

    @Test
    @DisplayName("命令起不来时判定为不可用且不抛异常")
    void shouldReportUnavailableWhenTheCommandCannotStart() {
        CommandLineRunner failing = new CommandLineRunner() {
            @Override
            public Result run(List<String> command, Duration timeout) throws IOException {
                throw new IOException("Cannot run program \"docker\"");
            }
        };
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(failing);

        assertThat(probe.isDockerDaemonReachable("docker"))
                .as("探测失败不是装配失败，只是让后端变成不可用")
                .isFalse();
    }

    @Test
    @DisplayName("kubectl 探测使用带超时参数的只读命令")
    void shouldProbeKubernetesWithAnExplicitRequestTimeout() {
        RecordingRunner runner = new RecordingRunner(0, "Client Version: v1.34.1", false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(
                runner, Duration.ofSeconds(3));

        boolean available = probe.isKubernetesClusterReachable("kubectl");

        assertThat(available).isTrue();
        assertThat(runner.lastCommand)
                .as("必须带上 --request-timeout，避免 kubectl 在内置重试里耗掉远超预算的时间")
                .containsExactly("kubectl", "version", "--request-timeout=3s");
    }

    @Test
    @DisplayName("集群不可达时判定为不可用")
    void shouldReportUnavailableWhenTheClusterIsUnreachable() {
        RecordingRunner runner = new RecordingRunner(
                1, "Unable to connect to the server: dial tcp [::1]:8080", false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        assertThat(probe.isKubernetesClusterReachable("kubectl")).isFalse();
    }

    @Test
    @DisplayName("可执行文件名为空白时判定为不可用且不执行任何命令")
    void shouldReportUnavailableForBlankExecutableNames() {
        RecordingRunner runner = new RecordingRunner(0, "", false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        assertThat(probe.isDockerDaemonReachable("  ")).isFalse();
        assertThat(probe.isKubernetesClusterReachable(null)).isFalse();
        assertThat(runner.invocations)
                .as("可执行文件名非法时不得白跑一次进程")
                .isZero();
    }

    @Test
    @DisplayName("空命令列表判定为不可用")
    void shouldReportUnavailableForAnEmptyCommand() {
        RecordingRunner runner = new RecordingRunner(0, "", false);
        CommandLineAvailabilityProbe probe = new CommandLineAvailabilityProbe(runner);

        assertThat(probe.isCommandAvailable(List.of())).isFalse();
        assertThat(probe.isCommandAvailable(null)).isFalse();
    }

    /** 记录命令的调用器替身 —— 替代真实起 docker / kubectl。 */
    private static final class RecordingRunner extends CommandLineRunner {

        /** 固定返回的退出码。 */
        private final int exitCode;

        /** 固定返回的输出。 */
        private final String output;

        /** 固定返回的超时标志。 */
        private final boolean timedOut;

        /** 最近一次执行的命令。 */
        private List<String> lastCommand = List.of();

        /** 执行次数。 */
        private int invocations;

        RecordingRunner(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
        }

        @Override
        public Result run(List<String> command, Duration timeout) {
            this.lastCommand = command;
            this.invocations++;
            return new Result(exitCode, output, timedOut);
        }
    }
}
