package io.github.itaudio.agentplatform.adapter.sandbox.container;

import io.github.itaudio.agentplatform.adapter.sandbox.AbstractSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.file.HostDirectoryFileAccess;
import io.github.itaudio.agentplatform.adapter.sandbox.file.SandboxFileAccess;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 容器化沙箱后端 —— 以 {@code docker} CLI 调用实现。
 *
 * <p><b>内置后端之一</b>（5.8）：与 {@code KubernetesSandboxBackend} 并列
 * 构成「至少两种可切换后端」。两者实现同一份 {@link SandboxBackend} 契约，
 * 切换后端时<b>同一份智能体定义无需修改</b>，
 * 且定义与策略对象中均不出现具体后端标识。
 *
 * <p><b>为什么用 CLI 而不是 Docker SDK</b>（环境约束）：
 * 内网 Maven 拉不到 Docker Java SDK 这类庞大构件；
 * CLI 调用已能覆盖创建 / 执行 / 销毁 / 传文件。
 *
 * <p><b>资源限制真实生效</b>：CPU / 内存 / 临时存储 / 执行超时
 * 全部翻译为 {@code docker run} 的真实参数
 * （{@code --cpus} / {@code --memory} / {@code --storage-opt} / 执行超时），
 * 不是只记在策略对象里。
 *
 * <p><b>会话隔离真实生效</b>：容器名由隔离标识的复合标识派生，
 * 且沙箱只把<b>自己的工作目录</b>挂载进去 ——
 * 一个会话无法访问另一个会话的文件系统。
 *
 * <p><b>为什么文件操作走 {@link HostDirectoryFileAccess}</b>：
 * 本后端把工作目录<b>绑定挂载</b>到宿主，宿主能看到同一份文件，
 * 因此可以直接用宿主路径读写。
 * 编排集群后端的工作卷<b>不在宿主上</b>，必须经 {@code kubectl exec} ——
 * 两者由 {@link SandboxFileAccess} 各自实现，<b>不共用路径实现</b>。
 *
 * <p><b>公共行为已下沉到 {@link AbstractSandboxBackend}</b>：
 * 参数校验、策略登记、路径逃逸防护与文件操作转发都在骨架里，
 * 本类只保留「创建 / 执行 / 销毁」三组后端特有动作 ——
 * 两个后端的行为一致性由骨架保证，而非靠两份近似代码「看起来一样」。
 */
public final class ContainerSandboxBackend extends AbstractSandboxBackend {

    /** 后端标识。 */
    public static final String BACKEND_ID = "container";

    /** 容器名前缀。 */
    private static final String CONTAINER_PREFIX = "agent-sandbox-";

    /**
     * 容器保活时长的最小宽限（秒）。
     *
     * <p><b>为什么需要它</b>：{@code docker run -d ... sleep N} 的 {@code N}
     * 若直接取策略的执行超时，短超时（如 5 秒）下容器可能在
     * {@code create → start} 尚未完成时便自行退出，使创建命令返回空错误。
     * 因此保活时长必须留出启动宽限，且不得短于单次执行超时，
     * 避免长命令执行到一半容器先退出。
     */
    private static final int MIN_CONTAINER_LIFETIME_SECONDS = 300;

    /** 命令行调用器。 */
    private final CommandLineRunner runner;

    /** docker 可执行文件名。 */
    private final String dockerExecutable;

    /** docker 在当前环境是否可用。 */
    private final AvailabilityProbe availabilityProbe;

    /**
     * 沙箱内文件访问 —— 宿主目录型（工作目录被绑定挂载到宿主）。
     */
    private final SandboxFileAccess fileAccess;

    /**
     * 创建容器化沙箱后端。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ContainerSandboxBackend(CommandLineRunner runner, AvailabilityProbe availabilityProbe) {
        this(runner, "docker", availabilityProbe);
    }

    /**
     * 创建容器化沙箱后端。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param dockerExecutable  docker 可执行文件名；不可为空白
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ContainerSandboxBackend(
            CommandLineRunner runner,
            String dockerExecutable,
            AvailabilityProbe availabilityProbe) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (dockerExecutable == null || dockerExecutable.isBlank()) {
            throw new IllegalArgumentException("docker 可执行文件名不能为空");
        }
        if (availabilityProbe == null) {
            throw new IllegalArgumentException("可用性探测器不能为空");
        }
        this.runner = runner;
        this.dockerExecutable = dockerExecutable.trim();
        this.availabilityProbe = availabilityProbe;
        this.fileAccess = new HostDirectoryFileAccess(CONTAINER_PREFIX);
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
    protected SandboxFileAccess fileAccess() {
        return fileAccess;
    }

    @Override
    protected void createBackend(
            SandboxIsolationKey key, String image, SandboxPolicy policy, Duration timeout) {
        String containerName = containerName(key);
        List<String> command = new ArrayList<>();
        command.add(dockerExecutable);
        command.add("run");
        command.add("-d");
        command.add("--name");
        command.add(containerName);
        // 资源限制 —— 真实落到 docker 参数上。
        command.add("--cpus");
        command.add(String.valueOf(policy.cpuLimit()));
        command.add("--memory");
        command.add(policy.memoryLimitMb() + "m");
        command.add("--tmpfs");
        command.add("/tmp:size=" + policy.ephemeralStorageMb() + "m");
        // 隔离模式 —— 平台治理意图落到 docker 参数上。
        //
        // CONTAINER：把本沙箱独有的工作目录挂载进容器 —— 工作目录按会话+沙箱划分，
        //   别的会话的沙箱看不到它。
        // PROCESS：不挂载宿主目录 —— 工作区完全在容器内部，
        //   隔离强度低于 CONTAINER，但不留宿主痕迹。
        if (policy.isolation() == SandboxPolicy.Isolation.CONTAINER) {
            Path workspace = workspaceOf(key);
            command.add("--mount");
            command.add("type=bind,source=" + workspace + ",target=/workspace");
            command.add("--workdir");
            command.add("/workspace");
        } else {
            command.add("--workdir");
            command.add("/tmp");
        }
        command.add(image);
        command.add("sleep");
        // 容器保活时长 = max(最小启动宽限, 执行超时)，避免短超时下容器在 start 完成前退出，
        // 也避免长命令执行到一半容器先退出。
        command.add(String.valueOf(Math.max(MIN_CONTAINER_LIFETIME_SECONDS, policy.timeoutSeconds())));

        CommandLineRunner.Result result = execute(command, timeout);
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "创建容器化沙箱 " + containerName + " 失败: " + result.output());
        }
    }

    @Override
    protected SandboxExecution executeInBackend(
            SandboxIsolationKey key, String command, Duration timeout) {
        List<String> dockerCommand = new ArrayList<>();
        dockerCommand.add(dockerExecutable);
        dockerCommand.add("exec");
        dockerCommand.add(containerName(key));
        dockerCommand.add("/bin/sh");
        dockerCommand.add("-c");
        dockerCommand.add(command);
        CommandLineRunner.Result result = execute(dockerCommand, timeout);
        if (result.timedOut()) {
            // 超时 → 执行被终止。
            // 退出码用 124（GNU timeout 对超时的约定），保持非负 ——
            // 契约约定退出码非负，超时由 timedOut 标志承载。
            return new SandboxExecution(124, result.output(), true);
        }
        return new SandboxExecution(result.exitCode(), result.output(), false);
    }

    @Override
    protected void destroyBackend(SandboxIsolationKey key) {
        List<String> command = new ArrayList<>();
        command.add(dockerExecutable);
        command.add("rm");
        command.add("-f");
        command.add(containerName(key));
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(30));
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "回收容器化沙箱 " + containerName(key) + " 失败: " + result.output());
        }
    }

    /**
     * 返回沙箱的工作目录。
     *
     * @param key 隔离标识
     * @return 工作目录路径
     */
    private static Path workspaceOf(SandboxIsolationKey key) {
        return Path.of(System.getProperty("java.io.tmpdir"))
                .resolve(CONTAINER_PREFIX + key.compositeId().replace('/', '-'));
    }

    /**
     * 返回容器名。
     *
     * @param key 隔离标识
     * @return 容器名
     */
    private static String containerName(SandboxIsolationKey key) {
        return CONTAINER_PREFIX + key.compositeId().replace('/', '-');
    }

    /**
     * 执行一条 docker 命令并把失败映射为契约异常。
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
                    "调用 " + dockerExecutable + " 失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 可用性探测器 —— 判断 docker 在当前环境是否可用。
     */
    @FunctionalInterface
    public interface AvailabilityProbe {

        /**
         * 判断 docker 当前是否可用。
         *
         * @return 可用返回 {@code true}
         */
        boolean available();
    }
}
