package io.github.itaudio.agentplatform.adapter.sandbox.firecracker;

import io.github.itaudio.agentplatform.adapter.sandbox.AbstractSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.file.HostDirectoryFileAccess;
import io.github.itaudio.agentplatform.adapter.sandbox.file.SandboxFileAccess;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Firecracker microVM 沙箱后端 —— 每用户一台独立轻量虚机。
 *
 * <p><b>为什么是新的后端而不是改造容器后端</b>：
 * 文章要求「计算环境可重建」与「每用户独立云端电脑」。
 * Firecracker 提供硬件级隔离与毫秒级快照恢复，
 * 而 {@link io.github.itaudio.agentplatform.adapter.sandbox.container.ContainerSandboxBackend}
 * 与 {@link io.github.itaudio.agentplatform.adapter.sandbox.kubernetes.KubernetesSandboxBackend}
 * 继续用于开发与降级，三者实现同一份 {@code SandboxBackend} 契约。
 *
 * <p><b>硬边界：状态不落 VM</b>：对话、进度、记忆与技能全部在服务端数据库；
 * microVM 只持有临时工作目录与快照。快照休眠保留内存与磁盘现场，
 * 唤醒后原工作目录仍可见，因此「重建计算环境」不丢任务。
 *
 * <p><b>共用共性骨架</b>：参数校验、策略登记、路径逃逸防护与文件操作转发
 * 全部在 {@link AbstractSandboxBackend} 中，本类只实现后端特有动作 ——
 * 不复制任何共性规则，避免规则分叉。
 *
 * <p><b>CLI 边界</b>：与容器 / 集群后端一致，经外部 CLI 落地，
 * 契约签名中<b>不出现</b>任何具体执行环境类型（零技术栈）。
 * 实际部署时由 {@code firecrackerctl} 完成 microVM 生命周期管理；
 * 本后端把资源上限、隔离模式、快照路径全部翻译为真实 CLI 参数。
 */
public final class FirecrackerSandboxBackend extends AbstractSandboxBackend {

    /** 后端标识。 */
    public static final String BACKEND_ID = "firecracker";

    /** 默认可执行文件名。 */
    public static final String DEFAULT_EXECUTABLE = "firecrackerctl";

    /** 工作目录名前缀。 */
    private static final String WORKSPACE_PREFIX = "agent-microvm-";

    /** CLI 调用器。 */
    private final CommandLineRunner runner;

    /** CLI 可执行文件名。 */
    private final String executable;

    /** 可用性探测。 */
    private final AvailabilityProbe availabilityProbe;

    /** 快照与工作目录的根目录。 */
    private final Path rootDirectory;

    /** 沙箱内的文件访问 —— 宿主目录型（共享工作目录在宿主真实可见）。 */
    private final SandboxFileAccess fileAccess;

    /** 隔离标识 → 最近一次快照路径。 */
    private final Map<SandboxIsolationKey, Path> snapshotPaths = new ConcurrentHashMap<>();

    /**
     * 构造 Firecracker 后端。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FirecrackerSandboxBackend(
            CommandLineRunner runner, AvailabilityProbe availabilityProbe) {
        this(runner, DEFAULT_EXECUTABLE, defaultRootDirectory(), availabilityProbe);
    }

    /**
     * 构造 Firecracker 后端 —— 可指定 CLI、根目录与探测器。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param executable        CLI 可执行文件名；不可为空白
     * @param rootDirectory     快照与工作目录根目录；不可为 {@code null}
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FirecrackerSandboxBackend(
            CommandLineRunner runner,
            String executable,
            Path rootDirectory,
            AvailabilityProbe availabilityProbe) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("Firecracker CLI 可执行文件名不能为空");
        }
        if (rootDirectory == null) {
            throw new IllegalArgumentException("快照与工作目录根目录不能为空");
        }
        if (availabilityProbe == null) {
            throw new IllegalArgumentException("可用性探测器不能为空");
        }
        this.runner = runner;
        this.executable = executable.trim();
        this.rootDirectory = rootDirectory;
        this.availabilityProbe = availabilityProbe;
        this.fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX, rootDirectory);
    }

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
        return availabilityProbe.available();
    }

    @Override
    protected boolean supportsSnapshotBackend() {
        return true;
    }

    @Override
    protected SandboxFileAccess fileAccess() {
        return fileAccess;
    }

    @Override
    protected String isolationArgument(SandboxPolicy.Isolation isolation) {
        // 平台隔离意图 → microVM 启动参数。
        return isolation.name().toLowerCase(Locale.ROOT);
    }

    @Override
    protected void createBackend(
            SandboxIsolationKey key, String image, SandboxPolicy policy, Duration timeout) {
        Path workspace = workspaceOf(key);
        try {
            Files.createDirectories(workspace);
        } catch (IOException exception) {
            throw new SandboxBackendException(
                    "创建 microVM 工作目录 " + workspace + " 失败: " + exception.getMessage(),
                    exception);
        }
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.add("create");
        command.add("--vm-id");
        command.add(vmId(key));
        command.add("--image");
        command.add(image);
        command.add("--workspace");
        command.add(workspace.toString());
        command.add("--snapshot");
        command.add(snapshotOf(key).toString());
        // 资源上限 —— 真实落到 microVM 启动参数上。
        command.add("--cpus");
        command.add(String.valueOf(policy.cpuLimit()));
        command.add("--memory-mb");
        command.add(String.valueOf(policy.memoryLimitMb()));
        command.add("--storage-mb");
        command.add(String.valueOf(policy.ephemeralStorageMb()));
        command.add("--timeout-seconds");
        command.add(String.valueOf(policy.timeoutSeconds()));
        // 隔离模式 —— 平台治理意图落到启动参数上。
        command.add("--isolation");
        command.add(isolationArgument(policy.isolation()));
        command.add("--no-network");
        CommandLineRunner.Result result = execute(command, timeout);
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "创建 microVM 沙箱 " + key.compositeId() + " 失败: " + result.output());
        }
    }

    @Override
    protected SandboxExecution executeInBackend(
            SandboxIsolationKey key, String command, Duration timeout) {
        List<String> vmCommand = new ArrayList<>();
        vmCommand.add(executable);
        vmCommand.add("exec");
        vmCommand.add("--vm-id");
        vmCommand.add(vmId(key));
        vmCommand.add("--");
        vmCommand.add(command);
        CommandLineRunner.Result result = execute(vmCommand, timeout);
        if (result.timedOut()) {
            // 超时 → 执行被终止；退出码 124 与另两个后端口径一致。
            return new SandboxExecution(124, result.output(), true);
        }
        return new SandboxExecution(result.exitCode(), result.output(), false);
    }

    @Override
    protected void suspendBackend(SandboxIsolationKey key) {
        List<String> command = List.of(
                executable, "suspend", "--vm-id", vmId(key), "--snapshot", snapshotOf(key).toString());
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(60));
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "保存 microVM 快照 " + key.compositeId() + " 失败: " + result.output());
        }
        snapshotPaths.put(key, snapshotOf(key));
    }

    @Override
    protected void resumeBackend(SandboxIsolationKey key) {
        Path snapshot = snapshotPaths.get(key);
        if (snapshot == null || !Files.isRegularFile(snapshot)) {
            throw new SandboxBackendException(
                    "microVM 快照 " + key.compositeId() + " 不存在，无法唤醒（请重新创建沙箱）");
        }
        SandboxPolicy policy = policyOf(key);
        List<String> command = List.of(
                executable, "resume", "--vm-id", vmId(key),
                "--snapshot", snapshot.toString(),
                "--timeout-seconds", String.valueOf(policy.timeoutSeconds()));
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(60));
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "从快照唤醒 microVM " + key.compositeId() + " 失败: " + result.output());
        }
        snapshotPaths.remove(key);
    }

    @Override
    protected void destroyBackend(SandboxIsolationKey key) {
        List<String> command = List.of(executable, "destroy", "--vm-id", vmId(key));
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(30));
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "回收 microVM " + key.compositeId() + " 失败: " + result.output());
        }
        snapshotPaths.remove(key);
    }

    /**
     * 返回沙箱的工作目录。
     *
     * @param key 隔离标识
     * @return 工作目录路径
     */
    private Path workspaceOf(SandboxIsolationKey key) {
        return rootDirectory.resolve(WORKSPACE_PREFIX + key.compositeId().replace('/', '-'));
    }

    /**
     * 返回快照文件路径。
     *
     * @param key 隔离标识
     * @return 快照路径
     */
    private Path snapshotOf(SandboxIsolationKey key) {
        return rootDirectory.resolve(WORKSPACE_PREFIX + key.compositeId().replace('/', '-') + ".snapshot");
    }

    /**
     * 返回 microVM 标识 —— 含会话与沙箱维度，保证结构性隔离。
     *
     * @param key 隔离标识
     * @return 虚机标识
     */
    private static String vmId(SandboxIsolationKey key) {
        return "microvm-" + key.compositeId().replace('/', '-');
    }

    /**
     * 执行一条 CLI 命令并把失败映射为契约异常。
     *
     * @param command 命令及参数
     * @param timeout 超时
     * @return 执行结果
     */
    private CommandLineRunner.Result execute(List<String> command, Duration timeout) {
        try {
            return runner.run(command, timeout);
        } catch (IOException exception) {
            throw new SandboxBackendException(
                    "调用 " + executable + " 失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 返回快照与工作目录的默认根目录。
     *
     * @return 默认根目录
     */
    private static Path defaultRootDirectory() {
        return Path.of(System.getProperty("java.io.tmpdir"));
    }

    /**
     * 可用性探测器 —— 判断 Firecracker CLI 与虚拟化能力在当前环境是否可用。
     */
    @FunctionalInterface
    public interface AvailabilityProbe {

        /**
         * 判断当前环境是否可用。
         *
         * @return 可用返回 {@code true}
         */
        boolean available();
    }

    /**
     * CLI 可用性探测器 —— 执行真实探测命令判定「真的能用」。
     */
    public static final class CommandLineAvailabilityProbe implements AvailabilityProbe {

        /** 探测命令的超时。 */
        private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);

        /** 命令行调用器。 */
        private final CommandLineRunner runner;

        /** CLI 可执行文件名。 */
        private final String executable;

        /** 探测命令是否成功的判定器。 */
        private final Predicate<CommandLineRunner.Result> successPredicate;

        /**
         * 构造探测器。
         *
         * @param runner     命令行调用器；不可为 {@code null}
         * @param executable CLI 可执行文件名；不可为空白
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public CommandLineAvailabilityProbe(CommandLineRunner runner, String executable) {
            this(runner, executable, CommandLineRunner.Result::succeeded);
        }

        /**
         * 构造探测器 —— 可注入成功判定器。
         *
         * @param runner          命令行调用器；不可为 {@code null}
         * @param executable      CLI 可执行文件名；不可为空白
         * @param successPredicate 探测结果判定器；不可为 {@code null}
         * @throws IllegalArgumentException 参数非法时抛出
         */
        public CommandLineAvailabilityProbe(
                CommandLineRunner runner,
                String executable,
                Predicate<CommandLineRunner.Result> successPredicate) {
            if (runner == null) {
                throw new IllegalArgumentException("命令行调用器不能为空");
            }
            if (executable == null || executable.isBlank()) {
                throw new IllegalArgumentException("Firecracker CLI 可执行文件名不能为空");
            }
            if (successPredicate == null) {
                throw new IllegalArgumentException("探测结果判定器不能为空");
            }
            this.runner = runner;
            this.executable = executable.trim();
            this.successPredicate = successPredicate;
        }

        @Override
        public boolean available() {
            try {
                return successPredicate.test(runner.run(List.of(executable, "version"), PROBE_TIMEOUT));
            } catch (IOException | RuntimeException exception) {
                return false;
            }
        }
    }
}
