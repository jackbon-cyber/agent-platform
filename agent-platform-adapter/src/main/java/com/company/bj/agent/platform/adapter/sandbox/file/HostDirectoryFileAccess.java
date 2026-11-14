package com.company.bj.agent.platform.adapter.sandbox.file;

import com.company.bj.agent.platform.spi.sandbox.SandboxBackend;
import com.company.bj.agent.platform.spi.sandbox.SandboxIsolationKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 宿主目录型文件访问 —— 工作目录被<b>绑定挂载</b>进执行环境时使用。
 *
 * <p><b>适用前提</b>：沙箱的工作目录在宿主文件系统上<b>真实可见</b>
 * （例如容器化后端的 {@code --mount type=bind}）。
 * 此时宿主可以直接读写该目录下的文件，无需经执行环境的中转。
 *
 * <p><b>不适用于编排集群</b>：Pod 内的 {@code emptyDir} 工作卷
 * <b>不存在于宿主文件系统上</b> —— 用本实现去读它只会读到宿主上一个
 * 永远为空的同名前缀目录，从而让产物投递<b>静默失效</b>。
 * 集群侧必须用 {@link RemoteExecFileAccess}。
 *
 * <p><b>路径语义</b>：入参是<b>已校验并归一化的工作目录内相对路径</b>
 * （见 {@code AbstractSandboxBackend.guardInsideWorkspace}）。
 * 本实现把它挂到本沙箱<b>独占</b>的宿主工作目录之下。
 * 即使入参被绕过校验，本实现仍会再做一次
 * {@code resolve + normalize + startsWith} 复核 ——
 * <b>纵深防御</b>：安全边界不依赖单一防线。
 */
public final class HostDirectoryFileAccess implements SandboxFileAccess {

    /** 工作目录名前缀。 */
    private final String workspacePrefix;

    /**
     * 以指定前缀创建宿主目录型文件访问。
     *
     * @param workspacePrefix 工作目录名前缀；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HostDirectoryFileAccess(String workspacePrefix) {
        if (workspacePrefix == null || workspacePrefix.isBlank()) {
            throw new IllegalArgumentException("工作目录名前缀不能为空");
        }
        this.workspacePrefix = workspacePrefix;
    }

    @Override
    public List<String> listFiles(SandboxIsolationKey key) {
        Path workspace = workspaceOf(key);
        if (!Files.isDirectory(workspace)) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        try (var stream = Files.walk(workspace)) {
            stream.filter(Files::isRegularFile).forEach(path -> files.add(path.toString()));
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "列举沙箱 " + key.compositeId() + " 内的文件失败: " + exception.getMessage(), exception);
        }
        return List.copyOf(files);
    }

    @Override
    public byte[] readFile(SandboxIsolationKey key, String filePath) {
        Path path = resolveInsideWorkspace(key, filePath);
        if (!Files.isRegularFile(path)) {
            throw new SandboxBackend.SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 内不存在文件: " + filePath);
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "读取沙箱 " + key.compositeId() + " 内的文件失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
        Path source = resolveInsideWorkspace(key, filePath);
        if (!Files.isRegularFile(source)) {
            throw new SandboxBackend.SandboxBackendException(
                    "沙箱 " + key.compositeId() + " 内不存在文件: " + filePath);
        }
        Path destination = Path.of(target);
        try {
            if (destination.getParent() != null) {
                Files.createDirectories(destination.getParent());
            }
            Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            throw new SandboxBackend.SandboxBackendException(
                    "产物投递失败（来源 " + key.compositeId() + "，目标 " + target + "）: "
                            + exception.getMessage(), exception);
        }
    }

    @Override
    public void cleanup(SandboxIsolationKey key) {
        deleteRecursively(workspaceOf(key));
    }

    /**
     * 解析沙箱内的工作目录路径 —— <b>纵深防御的第二道防线</b>。
     *
     * <p><b>路径穿越防护</b>：解析后的绝对路径必须仍位于本沙箱的工作目录内，
     * 否则拒绝 —— 否则 {@code ../../other-session} 就能读到别的会话的文件。
     *
     * <p><b>为什么这里还要再做一次</b>：后端骨架已经做过统一的逃逸校验，
     * 但本实现是<b>安全边界的实际执行点</b>，
     * 它不能假设上游一定校验过 —— <b>纵深防御</b>，两层都拦才算拦得住。
     *
     * @param key      隔离标识
     * @param filePath 文件路径（相对工作目录）
     * @return 解析后的绝对路径
     * @throws SandboxBackend.SandboxBackendException 路径逃逸出工作目录时抛出
     */
    private Path resolveInsideWorkspace(SandboxIsolationKey key, String filePath) {
        Path workspace = workspaceOf(key).toAbsolutePath().normalize();
        Path resolved = workspace.resolve(filePath).toAbsolutePath().normalize();
        if (!resolved.startsWith(workspace)) {
            throw new SandboxBackend.SandboxBackendException(
                    "路径逃逸出沙箱 " + key.compositeId() + " 的工作目录，拒绝访问: " + filePath);
        }
        return resolved;
    }

    /**
     * 返回沙箱的工作目录。
     *
     * @param key 隔离标识
     * @return 工作目录路径
     */
    private Path workspaceOf(SandboxIsolationKey key) {
        return Path.of(System.getProperty("java.io.tmpdir"))
                .resolve(workspacePrefix + key.compositeId().replace('/', '-'));
    }

    /**
     * 递归删除目录。
     *
     * @param directory 目录
     */
    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (var stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不掩盖主流程 —— 沙箱已被销毁。
                }
            });
        } catch (IOException ignored) {
            // 同上。
        }
    }
}
