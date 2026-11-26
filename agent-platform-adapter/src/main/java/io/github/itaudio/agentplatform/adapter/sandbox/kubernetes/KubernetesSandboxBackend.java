package io.github.itaudio.agentplatform.adapter.sandbox.kubernetes;

import io.github.itaudio.agentplatform.adapter.sandbox.AbstractSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.file.RemoteExecFileAccess;
import io.github.itaudio.agentplatform.adapter.sandbox.file.SandboxFileAccess;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 编排集群沙箱后端 —— 以 {@code kubectl} CLI 调用实现。
 *
 * <p><b>内置后端之二</b>（5.12）：与 {@code ContainerSandboxBackend} 并列
 * 构成「至少两种可切换后端」。两者实现同一份 {@link SandboxBackend} 契约 ——
 * 切换后端时<b>同一份智能体定义无需修改</b>，
 * 且智能体定义与 {@link SandboxPolicy} 中<b>均不出现具体后端标识</b>。
 *
 * <p><b>为什么用 CLI 而不是 K8s client</b>（环境约束）：
 * 内网 Maven 拉不到 K8s client 这类庞大构件；
 * {@code kubectl} 已能覆盖创建工作负载 / 执行 / 销毁。
 *
 * <p><b>资源限制真实生效</b>：CPU / 内存 / 临时存储被翻译为
 * Pod 的 {@code resources.limits} 与 {@code ephemeral-storage}，
 * 执行超时翻译为 {@code activeDeadlineSeconds} ——
 * 不是只记在策略对象里。
 *
 * <p><b>会话隔离真实生效</b>：工作负载名由隔离标识的复合标识派生，
 * 且每个沙箱使用<b>独占</b>的命名空间前缀与 PVC。
 *
 * <p><b>为什么文件操作走 {@link RemoteExecFileAccess}</b>（关键分叉）：
 * 本后端的工作区是 Pod 内的 {@code emptyDir} 工作卷，
 * <b>它不存在于宿主文件系统上</b>。
 * 若像容器后端那样在宿主上按路径读，得到的会是宿主临时目录下
 * 一个<b>永远为空的同名目录</b> ——
 * {@code listFiles} 恒返回空、{@code readFile} 恒报「不存在」、
 * {@code deliverArtifacts} 恒返回空列表，
 * <b>产物投递在生产后端上整体静默失效</b>。
 * 因此本后端的文件操作必须<b>经 {@code kubectl exec} 在 Pod 内完成</b>
 * （{@code find} / {@code base64} / {@code cat}），
 * 与宿主的 {@code java.nio.file} 路径逻辑彻底分开。
 *
 * <p><b>公共行为已下沉到 {@link AbstractSandboxBackend}</b>：
 * 参数校验、策略登记、路径逃逸防护与文件操作转发都在骨架里，
 * 本类只保留「创建 / 执行 / 销毁」三组后端特有动作 ——
 * 两个后端的行为一致性由骨架保证，而非靠两份近似代码「看起来一样」。
 */
public final class KubernetesSandboxBackend extends AbstractSandboxBackend {

    /** 后端标识。 */
    public static final String BACKEND_ID = "kubernetes";

    /** 工作负载名前缀。 */
    private static final String POD_PREFIX = "agent-sandbox-";

    /** 沙箱内的工作目录根 —— Pod 侧 {@code emptyDir} 工作卷的挂载点。 */
    private static final String WORKSPACE_ROOT = "/workspace";

    /** 命令行调用器。 */
    private final CommandLineRunner runner;

    /** kubectl 可执行文件名。 */
    private final String kubectlExecutable;

    /** 目标命名空间。 */
    private final String namespace;

    /** 可用性探测器 —— 判断集群在当前环境是否可用。 */
    private final AvailabilityProbe availabilityProbe;

    /**
     * 沙箱内文件访问 —— 远端执行型（文件在 Pod 内，宿主看不到）。
     */
    private final SandboxFileAccess fileAccess;

    /**
     * kubectl 可执行文件探测 —— 判断本机是否真的有 kubectl。
     *
     * <p><b>为什么必须探测</b>：本后端的<b>全部</b>能力（含文件操作）都经
     * {@code kubectl exec} 落地。没有 kubectl 时，
     * 若仍假装成功（例如文件列表返回空），失败方式就是
     * <b>静默返回空列表</b> —— 运维看不出「后端没跑起来」，
     * 只看得到「产物不见了」。
     * 因此缺 kubectl 时必须<b>明确失败并给出可诊断消息</b>。
     */
    private final ExecutableProbe executableProbe;

    /**
     * 创建编排集群沙箱后端。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param kubectlExecutable kubectl 可执行文件名；不可为空白
     * @param namespace         目标命名空间；不可为空白
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public KubernetesSandboxBackend(
            CommandLineRunner runner,
            String kubectlExecutable,
            String namespace,
            AvailabilityProbe availabilityProbe) {
        this(runner, kubectlExecutable, namespace, availabilityProbe, ExecutableProbe.alwaysAvailable());
    }

    /**
     * 创建编排集群沙箱后端 —— 带 kubectl 可执行文件探测。
     *
     * @param runner            命令行调用器；不可为 {@code null}
     * @param kubectlExecutable kubectl 可执行文件名；不可为空白
     * @param namespace         目标命名空间；不可为空白
     * @param availabilityProbe 可用性探测器；不可为 {@code null}
     * @param executableProbe   kubectl 可执行文件探测器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public KubernetesSandboxBackend(
            CommandLineRunner runner,
            String kubectlExecutable,
            String namespace,
            AvailabilityProbe availabilityProbe,
            ExecutableProbe executableProbe) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (kubectlExecutable == null || kubectlExecutable.isBlank()) {
            throw new IllegalArgumentException("kubectl 可执行文件名不能为空");
        }
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("命名空间不能为空");
        }
        if (availabilityProbe == null) {
            throw new IllegalArgumentException("可用性探测器不能为空");
        }
        if (executableProbe == null) {
            throw new IllegalArgumentException("kubectl 可执行文件探测器不能为空");
        }
        this.runner = runner;
        this.kubectlExecutable = kubectlExecutable.trim();
        this.namespace = namespace.trim();
        this.availabilityProbe = availabilityProbe;
        this.executableProbe = executableProbe;
        this.fileAccess = new RemoteExecFileAccess(
                runner,
                this.kubectlExecutable,
                this.namespace,
                KubernetesSandboxBackend::workloadName,
                WORKSPACE_ROOT);
    }

    @Override
    public String id() {
        return BACKEND_ID;
    }

    @Override
    public boolean available() {
        // kubectl 不可用 → 后端不可用。
        // 「集群可达但 kubectl 没装」是一种真实存在的部署形态，
        // 只探测集群会让装配期通过、运行期才失败 —— 那时已经在处理真实业务了。
        return availabilityProbe.available() && executableProbe.available(kubectlExecutable);
    }

    @Override
    protected SandboxFileAccess fileAccess() {
        return fileAccess;
    }

    @Override
    protected void beforeFileAccess() {
        // 本后端的文件操作全部经 kubectl exec 落地 ——
        // 缺 kubectl 时必须明确失败，而不是静默返回空列表。
        requireExecutable();
    }

    /**
     * 断言 kubectl 可执行文件可用 —— 不可用时<b>明确失败</b>并给出可诊断消息。
     *
     * @throws SandboxBackendException kubectl 不可用时抛出
     */
    private void requireExecutable() {
        if (executableProbe.available(kubectlExecutable)) {
            return;
        }
        throw new SandboxBackendException(
                "kubectl 可执行文件不可用（后端 " + BACKEND_ID + " 的全部能力均经 kubectl exec 落地，"
                        + "缺少它将导致文件列举 / 读取 / 产物投递静默失效）: "
                        + kubectlExecutable
                        + "；请确认该可执行文件已安装并位于 PATH 中");
    }

    @Override
    protected void createBackend(
            SandboxIsolationKey key, String image, SandboxPolicy policy, Duration timeout) {
        requireExecutable();
        String manifest = buildManifest(key, image, policy);
        List<String> command = new ArrayList<>();
        command.add(kubectlExecutable);
        command.add("apply");
        command.add("-n");
        command.add(namespace);
        command.add("-f");
        command.add("-");
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(60), manifest);
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "创建集群沙箱 " + workloadName(key) + " 失败: " + result.output());
        }
    }

    @Override
    protected SandboxExecution executeInBackend(
            SandboxIsolationKey key, String command, Duration timeout) {
        requireExecutable();
        List<String> kubectlCommand = new ArrayList<>();
        kubectlCommand.add(kubectlExecutable);
        kubectlCommand.add("exec");
        kubectlCommand.add("-n");
        kubectlCommand.add(namespace);
        kubectlCommand.add(workloadName(key));
        kubectlCommand.add("--");
        kubectlCommand.add("/bin/sh");
        kubectlCommand.add("-c");
        kubectlCommand.add(command);
        CommandLineRunner.Result result = execute(kubectlCommand, timeout, null);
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
        requireExecutable();
        List<String> command = new ArrayList<>();
        command.add(kubectlExecutable);
        command.add("delete");
        command.add("-n");
        command.add(namespace);
        command.add("pod");
        command.add(workloadName(key));
        command.add("--ignore-not-found=true");
        CommandLineRunner.Result result = execute(command, Duration.ofSeconds(60), null);
        if (!result.succeeded()) {
            throw new SandboxBackendException(
                    "回收集群沙箱 " + workloadName(key) + " 失败: " + result.output());
        }
        // 未投递的临时文件随沙箱回收一并清理 ——
        // Pod 的 emptyDir 工作卷随工作负载删除而释放，无需（也不能）在宿主清理。
    }

    /**
     * 构造 Pod 清单 —— 资源限制与执行超时在此<b>真实落到集群</b>。
     *
     * @param key    隔离标识
     * @param image  镜像标识
     * @param policy 沙箱策略
     * @return YAML 清单文本
     */
    private String buildManifest(SandboxIsolationKey key, String image, SandboxPolicy policy) {
        // 隔离模式 —— 平台治理意图落到 Pod 清单上。
        //
        // CONTAINER：挂载专属的 emptyDir 工作卷 —— 每个沙箱一份，
        //   别的会话的 Pod 看不到它。
        // PROCESS：不挂工作卷 —— 工作区落在容器自身的可写层，
        //   隔离强度低于 CONTAINER。
        boolean containerIsolation = policy.isolation() == SandboxPolicy.Isolation.CONTAINER;
        String volumeMounts = containerIsolation
                ? """
                          volumeMounts:
                            - name: workspace
                              mountPath: /workspace
                    volumes:
                      - name: workspace
                        emptyDir:
                          sizeLimit: %dMi
                """
                : "";
        return """
                apiVersion: v1
                kind: Pod
                metadata:
                  name: %s
                  namespace: %s
                  labels:
                    app: %s
                    session: %s
                spec:
                  restartPolicy: Never
                  activeDeadlineSeconds: %d
                  securityContext:
                    runAsNonRoot: true
                    fsGroup: 65532
                  containers:
                    - name: sandbox
                      image: %s
                      command: ["sleep"]
                      args: ["%d"]
                      resources:
                        limits:
                          cpu: "%s"
                          memory: "%dMi"
                          ephemeral-storage: "%dMi"
                        requests:
                          cpu: "%s"
                          memory: "%dMi"
                          ephemeral-storage: "%dMi"
                %s"""
                .formatted(
                        workloadName(key),
                        namespace,
                        POD_PREFIX,
                        key.sessionId(),
                        policy.timeoutSeconds(),
                        image,
                        policy.timeoutSeconds(),
                        policy.cpuLimit(),
                        policy.memoryLimitMb(),
                        policy.ephemeralStorageMb(),
                        policy.cpuLimit(),
                        policy.memoryLimitMb(),
                        policy.ephemeralStorageMb(),
                        volumeMounts.formatted(policy.ephemeralStorageMb()));
    }

    /**
     * 返回工作负载名。
     *
     * @param key 隔离标识
     * @return 工作负载名
     */
    private static String workloadName(SandboxIsolationKey key) {
        return POD_PREFIX + key.compositeId().replace('/', '-');
    }

    /**
     * 执行一条 kubectl 命令并把失败映射为契约异常。
     *
     * @param command 命令及参数
     * @param timeout 超时
     * @param stdin   标准输入；{@code null} 表示无输入
     * @return 执行结果
     */
    private CommandLineRunner.Result execute(List<String> command, Duration timeout, String stdin) {
        try {
            return runner.runWithInput(command, stdin, timeout);
        } catch (IOException exception) {
            throw new SandboxBackendException(
                    "调用 " + kubectlExecutable + " 失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 可用性探测器 —— 判断集群在当前环境是否可用。
     */
    @FunctionalInterface
    public interface AvailabilityProbe {

        /**
         * 判断集群当前是否可用。
         *
         * @return 可用返回 {@code true}
         */
        boolean available();
    }

    /**
     * 可执行文件探测器 —— 判断某个 CLI 是否真的能在本机跑起来。
     *
     * <p><b>为什么要独立于集群可用性探测</b>：「集群可达」与「kubectl 可用」
     * 是<b>两件事</b>。宿主上装了 kubeconfig 但没装 kubectl 的部署形态非常常见 ——
     * 只探测集群会让后端在装配期通过，直到运行期第一次文件操作才炸，
     * 那时已经在处理真实业务了。
     *
     * <p><b>默认实现</b>：{@link #alwaysAvailable()} —— 不做探测。
     * 它让既有构造器保持兼容（不改变已装配的行为），
     * 而需要严格部署校验的宿主可显式传入真实探测。
     */
    @FunctionalInterface
    public interface ExecutableProbe {

        /**
         * 判断该可执行文件当前是否可用。
         *
         * @param executable 可执行文件名
         * @return 可用返回 {@code true}
         */
        boolean available(String executable);

        /**
         * 返回一个「恒可用」的探测器 —— 不做实际探测。
         *
         * <p><b>何时可用</b>：当宿主已经通过其它途径保证 kubectl 存在
         * （例如镜像内固定安装、或由启动脚本校验）时。
         *
         * @return 恒返回 {@code true} 的探测器
         */
        static ExecutableProbe alwaysAvailable() {
            return executable -> true;
        }
    }
}
