package io.github.itaudio.agentplatform.adapter.sandbox.file;

import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 沙箱后端通用的宿主目录型文件访问。
 *
 * <p><b>什么时候复用本类</b>：沙箱的工作目录在宿主文件系统上<b>真实可见</b>
 * （容器后端的绑定挂载、microVM 后端的共享工作目录都是这种形态）。
 * 此时宿主可直接读写工作目录，无需经远端命令中转。
 *
 * <p><b>什么时候不能用本类</b>：工作目录只存在于远端执行环境内部
 * （例如编排集群 Pod 内的 {@code emptyDir}）——
 * 必须用 {@link RemoteExecFileAccess} 经 {@code kubectl exec} 完成，
 * 否则产物投递会静默失效。
 *
 * <p><b>路径语义</b>：入参是已由后端骨架校验并归一化的工作目录内相对路径。
 * 本实现仍会做 {@code resolve + normalize + startsWith} 与真实路径复核，
 * 作为纵深防御的第二道防线。
 */
public final class HostDirectoryFileAccess implements SandboxFileAccess {

    /**
     * 日志门面 —— 用 JDK 内置的 {@link System.Logger}。
     *
     * <p><b>为什么不用 slf4j</b>：本模块**没有任何日志依赖**，
     * 引入它属于架构变更（新增第三方栈），代价远大于收益。
     * JDK 自带的 {@code System.Logger} 走 {@code java.util.logging}，
     * 运行时可桥接到任意日志实现，**不新增依赖**。
     */
    private static final System.Logger LOGGER =
            System.getLogger(HostDirectoryFileAccess.class.getName());

    /** 工作目录名前缀。 */
    private final String workspacePrefix;

    /**
     * 以指定前缀创建宿主目录型文件访问。
     *
     * @param workspacePrefix 工作目录名前缀；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HostDirectoryFileAccess(String workspacePrefix) {
        this(workspacePrefix, Path.of(System.getProperty("java.io.tmpdir")));
    }

    /**
     * 以指定前缀与根目录创建宿主目录型文件访问。
     *
     * <p><b>为什么要允许指定根目录</b>：microVM 后端把工作目录放在
     * 后端自己管理的持久目录中，而不是 {@code java.io.tmpdir}。
     * 复用本类而非复制一份路径逻辑，才能让「什么路径危险」
     * 在宿主目录型后端之间仍然只有一处定义。
     *
     * @param workspacePrefix 工作目录名前缀；不可为空白
     * @param rootDirectory   工作目录的根目录；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public HostDirectoryFileAccess(String workspacePrefix, Path rootDirectory) {
        if (workspacePrefix == null || workspacePrefix.isBlank()) {
            throw new IllegalArgumentException("工作目录名前缀不能为空");
        }
        if (rootDirectory == null) {
            throw new IllegalArgumentException("工作目录根目录不能为空");
        }
        this.workspacePrefix = workspacePrefix;
        this.rootDirectory = rootDirectory;
    }

    /** 工作目录根目录。 */
    private final Path rootDirectory;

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
        // 越界的链接条目在此**被过滤掉**，而不是在列举阶段抛异常 ——
        // 列举是发现型操作：沙箱内只要存在一个指向外部的链接，
        // 整个工作目录就列不出来，等于让「创建链接」成为打废产物投递的拒绝服务手段。
        // 被过滤的条目在**读取或投递**时仍会被硬性拒绝 —— 安全边界不因此放松。
        return List.copyOf(filterEscapingLinks(key, workspace, files));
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
            Files.copy(source, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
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
     * <p><b>词法校验之后还要再做真实路径校验</b>：词法只看路径的字面形态，
     * 看不见符号链接的真实指向 —— {@code link.txt} 段名完全合法，
     * 却可能指向工作目录之外的文件。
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
        guardAgainstSymlinkEscape(key, workspace, resolved, filePath);
        return resolved;
    }

    /**
     * 真实路径边界校验 —— 拦<b>隐式</b>的链接越界。
     *
     * <p><b>判定顺序</b>（每一步都有明确理由，不可随意调换）：
     * <ol>
     *   <li><b>目标不存在</b> → 直接放行。
     *       不存在的路径<b>读不出内容</b>，不构成越界读取；
     *       且此处若抛「解析失败」会把正常的「文件不存在」
     *       包装成技术错误，<b>语义退化</b>。</li>
     *   <li><b>真实路径解析不可用</b> → 直接放行（退回词法口径）。
     *       宿主不支持链接解析或无权限时本就<b>没有</b>链接越界风险。</li>
     *   <li><b>目标的真实路径不位于工作目录的真实路径之下</b> → 拒绝。</li>
     * </ol>
     *
     * <p><b>为什么比较基准也要真实路径</b>：宿主临时目录本身可能就是链接
     * （例如部分平台 {@code /var} → {@code /private/var}）。
     * 用未归一化的工作目录去比较归一化后的目标，会<b>误判为越界</b>。
     *
     * <p><b>为什么用 {@code Path.startsWith} 而非字符串 {@code startsWith}</b>：
     * 路径比较必须按<b>路径段</b>进行 ——
     * {@code /tmp/ws2/x} 与 {@code /tmp/ws} 是不同段，前者<b>不</b>位于后者之下。
     * 字符串比较会把 {@code ws2} 误判为 {@code ws} 的子串，造成漏判。
     *
     * @param key      隔离标识
     * @param workspace 工作目录（已绝对化并归一化）
     * @param resolved 目标路径（已绝对化并归一化）
     * @param filePath 原始文件路径（用于错误消息）
     * @throws SandboxBackend.SandboxBackendException 目标真实路径逃逸出工作目录时抛出
     */
    private void guardAgainstSymlinkEscape(
            SandboxIsolationKey key, Path workspace, Path resolved, String filePath) {
        if (!Files.exists(resolved)) {
            return;
        }
        Path realWorkspace = realPathOrNull(workspace);
        Path realTarget = realPathOrNull(resolved);
        if (realWorkspace == null || realTarget == null) {
            return;
        }
        if (!realTarget.startsWith(realWorkspace)) {
            LOGGER.log(System.Logger.Level.WARNING,
                    "拒绝越界路径访问: " + key.compositeId() + " -> " + filePath
                            + "（真实路径 " + realTarget + " 位于工作目录之外）");
            throw new SandboxBackend.SandboxBackendException(
                    "路径逃逸出沙箱 " + key.compositeId() + " 的工作目录，拒绝访问: " + filePath);
        }
    }

    /**
     * 过滤掉真实路径越界的链接条目。
     *
     * <p><b>为什么过滤而不是抛异常</b>：见 {@link #listFiles} 的说明 ——
     * 抛异常会让「工作目录内存在一个越界链接」等价于
     * 「整个工作目录不可列举」，构成拒绝服务。
     *
     * @param key       隔离标识
     * @param workspace 工作目录
     * @param candidates 候选文件路径
     * @return 仅含未越界的文件路径
     */
    private List<String> filterEscapingLinks(
            SandboxIsolationKey key, Path workspace, List<String> candidates) {
        Path realWorkspace = realPathOrNull(workspace.toAbsolutePath().normalize());
        if (realWorkspace == null) {
            // 真实路径不可用 —— 无从判定越界，退回原样返回。
            return candidates;
        }
        List<String> retained = new ArrayList<>(candidates.size());
        for (String candidate : candidates) {
            Path realTarget = realPathOrNull(Path.of(candidate));
            if (realTarget == null || realTarget.startsWith(realWorkspace)) {
                retained.add(candidate);
                continue;
            }
            // 被过滤的条目必须**留下痕迹** —— 越界事实要可观测，
            // 否则「有链接指向外部」这件事会无声消失。
            LOGGER.log(System.Logger.Level.WARNING,
                    "列举时过滤掉越界链接: " + key.compositeId() + " -> " + candidate);
        }
        return retained;
    }

    /**
     * 取路径的真实路径 —— 解析符号链接的真实指向。
     *
     * <p><b>为什么解析失败返回 {@code null} 而不是抛异常</b>：
     * 宿主不支持符号链接（Windows 未开开发者模式）、无权限、路径不存在时都会失败。
     * 这些情况下<b>没有</b>链接越界风险，退回词法口径是安全的；
     * 抛异常只会把环境差异变成业务失败。
     *
     * @param path 路径
     * @return 真实路径；解析不可用时返回 {@code null}
     */
    private static Path realPathOrNull(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException | SecurityException exception) {
            return null;
        }
    }

    /**
     * 返回沙箱的工作目录。
     *
     * @param key 隔离标识
     * @return 工作目录路径
     */
    private Path workspaceOf(SandboxIsolationKey key) {
        return rootDirectory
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
