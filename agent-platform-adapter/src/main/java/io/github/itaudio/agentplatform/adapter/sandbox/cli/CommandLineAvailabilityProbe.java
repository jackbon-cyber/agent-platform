package io.github.itaudio.agentplatform.adapter.sandbox.cli;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * 命令行可用性探测器 —— 判断外部 CLI <b>真的能用</b>，而不只是「文件在 PATH 里」。
 *
 * <p><b>为什么不能只看文件存在性</b>：
 * 「{@code docker.exe} 在 PATH 里」与「docker daemon 真的在跑」是两件事。
 * 典型的反例是 Windows 上的 Docker Desktop 未启动 ——
 * 可执行文件一直在，但连不上 {@code dockerDesktopLinuxEngine} 命名管道。
 * 只查存在性会让平台<b>在装配期误判后端可用</b>，
 * 直到真实业务要建沙箱时才失败 —— 那时已经在处理请求了。
 *
 * <p><b>探测口径</b>：执行一条<b>只读、零副作用</b>的命令并看退出码。
 * docker 用 {@code docker version --format ...}（问 daemon 版本），
 * kubectl 用 {@code kubectl version --request-timeout=...}（问集群版本）。
 * 两条命令都<b>不创建任何资源</b>。
 *
 * <p><b>超时是硬约束</b>：探测必须能在可预期的时间内返回。
 * CLI 卡住（例如 daemon 半死、集群网络黑洞）不能让装配一直等下去 ——
 * 超过 {@link #DEFAULT_TIMEOUT} 即判定为不可用。
 * 超时后进程被<b>强制销毁</b>（{@link CommandLineRunner} 已实现），
 * 不留孤儿进程。
 *
 * <p><b>失败一律视为不可用</b>：命令起不来、退出码非零、超时 ——
 * 三种情况对「这个后端能不能用」的回答都是「不能」。
 * 探测本身<b>不抛异常</b>：探测失败不是装配失败，
 * 它只是让后端变成不可用，由装配期决定要不要拒绝这次装配。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 {@link CommandLineRunner}。
 */
public final class CommandLineAvailabilityProbe {

    /** 默认探测超时。 */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);

    /** 命令行调用器。 */
    private final CommandLineRunner runner;

    /** 探测超时。 */
    private final Duration timeout;

    /**
     * 构造探测器 —— 使用默认超时。
     *
     * @param runner 命令行调用器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public CommandLineAvailabilityProbe(CommandLineRunner runner) {
        this(runner, DEFAULT_TIMEOUT);
    }

    /**
     * 构造探测器。
     *
     * @param runner  命令行调用器；不可为 {@code null}
     * @param timeout 探测超时；不可为 {@code null} 且必须为正
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public CommandLineAvailabilityProbe(CommandLineRunner runner, Duration timeout) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("探测超时必须为正");
        }
        this.runner = runner;
        this.timeout = timeout;
    }

    /**
     * 判断一条命令当前是否<b>真的可用</b>。
     *
     * @param command 命令及参数；不可为空
     * @return 命令成功执行且退出码为零时返回 {@code true}
     */
    public boolean isCommandAvailable(List<String> command) {
        if (command == null || command.isEmpty()) {
            return false;
        }
        try {
            CommandLineRunner.Result result = runner.run(command, timeout);
            return result.succeeded();
        } catch (IOException exception) {
            // 命令起不来（可执行文件不存在、权限不足、无权限创建进程）——
            // 对「能不能用」的回答就是「不能」。
            return false;
        }
    }

    /**
     * 判断 docker 当前是否真的可用（daemon 能否连上）。
     *
     * @param dockerExecutable docker 可执行文件名；不可为空白
     * @return daemon 可达时返回 {@code true}
     */
    public boolean isDockerDaemonReachable(String dockerExecutable) {
        if (dockerExecutable == null || dockerExecutable.isBlank()) {
            return false;
        }
        // `docker version` 同时打印客户端与服务端版本；
        // 只要服务端版本取不到（daemon 未启动），退出码即为非零。
        return isCommandAvailable(CommandLineRunner.command(
                dockerExecutable.trim(), "version", "--format", "{{.Server.Version}}"));
    }

    /**
     * 判断 kubectl 当前是否真的可用（集群能否连上）。
     *
     * <p>{@code --request-timeout} 同时约束 kubectl 自身的请求超时，
     * 避免它在内置重试里耗掉远超我们预算的时间。
     *
     * @param kubectlExecutable kubectl 可执行文件名；不可为空白
     * @return 集群可达时返回 {@code true}
     */
    public boolean isKubernetesClusterReachable(String kubectlExecutable) {
        if (kubectlExecutable == null || kubectlExecutable.isBlank()) {
            return false;
        }
        long timeoutSeconds = Math.max(1L, timeout.toSeconds());
        return isCommandAvailable(CommandLineRunner.command(
                kubectlExecutable.trim(),
                "version",
                "--request-timeout=" + timeoutSeconds + "s"));
    }
}
