package io.github.itaudio.agentplatform.adapter.sandbox.file;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 远端执行型文件访问 —— 工作目录<b>不在宿主文件系统上</b>时使用。
 *
 * <p><b>适用前提</b>：沙箱的文件位于执行环境内部
 * （例如编排集群后端 Pod 内的 {@code emptyDir} 工作卷），
 * 宿主<b>看不到</b>这份文件。此时文件操作必须<b>经执行环境的中转</b>：
 * {@code kubectl exec ... -- cat / ls / cp}。
 *
 * <p><b>为什么绝不能复用宿主路径逻辑</b>：宿主上那个同名前缀的目录
 * （{@code java.io.tmpdir} 下的空目录）与 Pod 内的工作卷<b>没有任何关系</b>。
 * 在宿主上 {@code Files.isDirectory(workspace)} 为假 → {@code listFiles} 返回空、
 * {@code readFile} 恒报「不存在」、{@code deliverArtifacts} 恒返回空列表 ——
 * <b>产物投递在生产后端上整体失效</b>，且失效方式是「静默返回空」，
 * 比报错更难发现。
 *
 * <p><b>路径语义</b>：入参是<b>已校验并归一化的工作目录内相对路径</b>
 * （见 {@code AbstractSandboxBackend.guardInsideWorkspace}）。
 * 本实现把它挂到 Pod 内的工作目录根（{@link #workspaceRoot}）之下。
 *
 * <p><b>为什么仍要在本层做一次路径归一化</b>（纵深防御）：
 * 相对路径会被拼进 {@code /bin/sh -c} 的命令行，
 * 未归一化的 {@code ..} 会让命令触及工作目录之外的文件。
 * 本层把路径固定在工作目录根之下，
 * 使沙箱内文件操作<b>不可能</b>越出工作区 ——
 * 即使上游的校验被绕过，这里仍会拦下。
 *
 * <p><b>二进制安全</b>：文件内容经 {@code base64} 传输 —— 产物可能是二进制文件，
 * 直接按文本搬运会破坏内容。
 *
 * <p><b>零技术栈</b>：只依赖 {@link CommandLineRunner} 与 spi 契约类型。
 */
public final class RemoteExecFileAccess implements SandboxFileAccess {

    /** 文件操作命令的超时。 */
    private static final Duration OPERATION_TIMEOUT = Duration.ofSeconds(60);

    /** 命令行调用器。 */
    private final CommandLineRunner runner;

    /** 可执行文件名（如 {@code kubectl}）。 */
    private final String executable;

    /** 目标命名空间。 */
    private final String namespace;

    /** 工作负载名解析器 —— 由隔离标识派生 Pod 名。 */
    private final WorkloadNamer workloadNamer;

    /** 沙箱内的工作目录根（绝对路径）。 */
    private final String workspaceRoot;

    /**
     * 创建远端执行型文件访问。
     *
     * @param runner        命令行调用器；不可为 {@code null}
     * @param executable    可执行文件名；不可为空白
     * @param namespace     目标命名空间；不可为空白
     * @param workloadNamer 工作负载名解析器；不可为 {@code null}
     * @param workspaceRoot 沙箱内的工作目录根；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RemoteExecFileAccess(
            CommandLineRunner runner,
            String executable,
            String namespace,
            WorkloadNamer workloadNamer,
            String workspaceRoot) {
        if (runner == null) {
            throw new IllegalArgumentException("命令行调用器不能为空");
        }
        if (executable == null || executable.isBlank()) {
            throw new IllegalArgumentException("可执行文件名不能为空");
        }
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("命名空间不能为空");
        }
        if (workloadNamer == null) {
            throw new IllegalArgumentException("工作负载名解析器不能为空");
        }
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            throw new IllegalArgumentException("沙箱内的工作目录根不能为空");
        }
        this.runner = runner;
        this.executable = executable.trim();
        this.namespace = namespace.trim();
        this.workloadNamer = workloadNamer;
        this.workspaceRoot = workspaceRoot.trim();
    }

    @Override
    public List<String> listFiles(SandboxIsolationKey key) {
        // 用 find 而不是 ls -R —— 递归列举普通文件，且输出格式稳定（每行一个路径）。
        String output = exec(key, "find " + workspaceRoot + " -type f 2>/dev/null || true");
        List<String> files = new ArrayList<>();
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                files.add(trimmed);
            }
        }
        return List.copyOf(files);
    }

    @Override
    public byte[] readFile(SandboxIsolationKey key, String filePath) {
        String remotePath = resolveInsideWorkspace(key, filePath);
        // base64 传输 —— 产物可能是二进制文件，按文本搬运会破坏内容。
        String output = exec(key, "base64 " + remotePath);
        String encoded = output.replaceAll("\\s", "");
        if (encoded.isEmpty()) {
            throw new SandboxBackend.SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 内不存在文件: " + filePath);
        }
        try {
            return Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "读取沙箱 " + key.compositeId() + " 内的文件失败（内容无法解码）: "
                            + filePath, exception);
        }
    }

    @Override
    public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
        String remotePath = resolveInsideWorkspace(key, filePath);
        byte[] content = readFile(key, filePath);
        // 目标在宿主侧 —— 内容经 stdin 送回宿主再落盘。
        List<String> command = new ArrayList<>();
        command.add(executable);
        command.add("exec");
        command.add("-i");
        command.add("-n");
        command.add(namespace);
        command.add(workloadNamer.workloadName(key));
        command.add("--");
        command.add("cat");
        command.add(remotePath);
        CommandLineRunner.Result result;
        try {
            result = runner.runWithInput(command, new String(content, StandardCharsets.ISO_8859_1),
                    OPERATION_TIMEOUT);
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "调用 " + executable + " 失败: " + exception.getMessage(), exception);
        }
        if (!result.succeeded()) {
            throw new SandboxBackend.SandboxBackendException(
                    "产物投递失败（来源 " + key.compositeId() + "，目标 " + target + "）: "
                            + result.output());
        }
        writeToHost(target, content);
    }

    @Override
    public void cleanup(SandboxIsolationKey key) {
        // 工作卷随工作负载删除而释放 —— 集群侧无需（也不能）在宿主清理。
    }

    /**
     * 在沙箱内执行一条命令并返回其输出。
     *
     * @param key     隔离标识
     * @param command 沙箱内的命令
     * @return 命令输出
     */
    private String exec(SandboxIsolationKey key, String command) {
        List<String> kubectlCommand = new ArrayList<>();
        kubectlCommand.add(executable);
        kubectlCommand.add("exec");
        kubectlCommand.add("-n");
        kubectlCommand.add(namespace);
        kubectlCommand.add(workloadNamer.workloadName(key));
        kubectlCommand.add("--");
        kubectlCommand.add("/bin/sh");
        kubectlCommand.add("-c");
        kubectlCommand.add(command);
        CommandLineRunner.Result result;
        try {
            result = runner.run(kubectlCommand, OPERATION_TIMEOUT);
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "调用 " + executable + " 失败: " + exception.getMessage(), exception);
        }
        if (result.timedOut()) {
            throw new SandboxBackend.SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 内的文件操作超时（"
                            + OPERATION_TIMEOUT.toSeconds() + " 秒）");
        }
        if (result.exitCode() != 0) {
            throw new SandboxBackend.SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 内的文件操作失败: " + result.output());
        }
        return result.output();
    }

    /**
     * 把内容写到宿主侧的投递目标。
     *
     * @param target  宿主侧目标路径
     * @param content 文件内容
     */
    private static void writeToHost(String target, byte[] content) {
        java.nio.file.Path destination = java.nio.file.Path.of(target);
        try {
            if (destination.getParent() != null) {
                java.nio.file.Files.createDirectories(destination.getParent());
            }
            java.nio.file.Files.write(destination, content);
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "产物投递失败（目标 " + target + "）: " + exception.getMessage(), exception);
        }
    }

    /**
     * 解析沙箱内的文件路径 —— 挂到工作目录根之下并归一化。
     *
     * <p><b>为什么仍要做路径归一化</b>：路径会被拼进 {@code /bin/sh -c} 的命令行，
     * 未归一化的 {@code ..} 会让命令触及工作目录之外的文件。
     * 这里把路径固定在工作目录根之下，
     * 使沙箱内文件操作<b>不可能</b>越出工作区。
     *
     * <p><b>为什么不用 {@code java.nio.file.Path}</b>：宿主是 Windows 时
     * {@code Path.of("/workspace/x")} 会按 Windows 语义解析成带盘符的相对路径，
     * 归一化结果与 Pod 内的实际路径对不上。
     * 沙箱内的路径一律是 POSIX 形态，因此这里手工归一化，
     * 保证「宿主上算出来的路径」与「Pod 里看到的路径」一致。
     *
     * @param key      隔离标识
     * @param filePath 沙箱内的文件路径（相对工作目录）
     * @return 归一化后的绝对路径
     * @throws SandboxBackendException 路径逃逸出工作目录时抛出
     */
    private String resolveInsideWorkspace(SandboxIsolationKey key, String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        String root = workspaceRoot.endsWith("/")
                ? workspaceRoot.substring(0, workspaceRoot.length() - 1)
                : workspaceRoot;
        String candidate = root + "/" + filePath;
        String normalized = normalizePosix(candidate);
        if (!normalized.startsWith(root + "/") && !normalized.equals(root)) {
            throw new SandboxBackend.SandboxBackendException(
                    "路径逃逸出沙箱 " + key.compositeId() + " 的工作目录，拒绝访问: " + filePath);
        }
        return normalized;
    }

    /**
     * 按 POSIX 语义归一化路径 —— 解析 {@code .} 与 {@code ..}。
     *
     * <p><b>为什么不用 {@code java.nio.file.Path}</b>：宿主是 Windows 时
     * {@code Path.of("/workspace/x")} 会按 Windows 语义解析成带盘符的相对路径，
     * 归一化结果与 Pod 内的实际路径对不上。
     * 沙箱内的路径一律是 POSIX 形态，因此这里手工归一化，
     * 保证「宿主上算出来的路径」与「Pod 里看到的路径」一致。
     *
     * @param path 待归一化的 POSIX 路径
     * @return 归一化后的绝对路径
     */
    private static String normalizePosix(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (!segments.isEmpty()) {
                    segments.remove(segments.size() - 1);
                }
                continue;
            }
            segments.add(segment);
        }
        return "/" + String.join("/", segments);
    }

    /**
     * 工作负载名解析器 —— 由隔离标识派生 Pod 名。
     *
     * <p><b>为什么抽成接口</b>：Pod 名的派生规则属于后端自身，
     * 而文件访问只关心「这个沙箱对应哪个工作负载」——
     * 抽出来避免文件访问反向依赖具体后端的命名细节。
     */
    @FunctionalInterface
    public interface WorkloadNamer {

        /**
         * 返回该沙箱对应的工作负载名。
         *
         * @param key 隔离标识
         * @return 工作负载名
         */
        String workloadName(SandboxIsolationKey key);
    }
}
