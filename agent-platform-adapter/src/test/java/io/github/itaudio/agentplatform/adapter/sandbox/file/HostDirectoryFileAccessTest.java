package io.github.itaudio.agentplatform.adapter.sandbox.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 宿主侧沙箱文件访问的<b>真实路径边界</b>守护。
 *
 * <p><b>本测试防的是哪类缺陷</b>：
 * 词法归一化（{@code resolve + normalize + startsWith}）只看路径的<b>字面形态</b>，
 * 看不见符号链接的<b>真实指向</b>。工作目录内一个名为 {@code link.txt} 的符号链接，
 * 段名完全合法（不含 {@code ..}），词法校验判定它「在目录内」从而放行 ——
 * 随后由宿主文件系统解析链接，读到了<b>工作目录之外</b>的文件。
 *
 * <p><b>这个缺口破坏了什么</b>：{@code openspec/specs/agent-sandbox/spec.md}
 * 的「沙箱的会话隔离」明确承诺「一个会话 SHALL NOT 访问另一个会话的沙箱文件系统」。
 * 词法校验之下，一个会话可以经链接读到<b>任何</b>会话的文件 ——
 * 承诺在最常见的攻击形态下失效。
 *
 * <p><b>本测试如何反证</b>：在工作目录内建一个指向工作目录<b>之外</b>的符号链接，
 * 断言读取被拒绝；再建一个指向工作目录<b>之内</b>的符号链接，
 * 断言读取<b>成功</b>（确保真实路径校验不误伤合法用法）。
 *
 * <p><b>为什么链接用例可条件跳过</b>：Windows 需开发者模式或管理员权限才能创建符号链接。
 * 无法创建时以 <b>skipped</b> 结束并写明原因 ——
 * <b>绝不伪装通过</b>（伪装通过会让缺口在别的机器上无声复活）。
 */
class HostDirectoryFileAccessTest {

    /** 工作目录名前缀 —— 与容器后端保持一致。 */
    private static final String WORKSPACE_PREFIX = "agent-sandbox-";

    /** 会话与沙箱标识。 */
    private static final SandboxIsolationKey KEY =
            new SandboxIsolationKey("session-1", "sandbox-1");

    /** 工作目录之外的目标文件内容。 */
    private static final String OUTSIDE_CONTENT = "工作目录之外的内容";

    /** 工作目录之内的文件内容。 */
    private static final String INSIDE_CONTENT = "工作目录之内的内容";

    @Test
    @DisplayName("真实路径边界：指向工作目录之外的符号链接必须被拒绝")
    void symlinkPointingOutsideWorkspaceIsRejected() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Path workspace = workspaceOf();
        Path outside = outsideTargetFile();
        Files.createDirectories(workspace);
        Files.writeString(outside, OUTSIDE_CONTENT);
        try {
            createSymbolicLink(workspace.resolve("link.txt"), outside);

            assertThatThrownBy(() -> fileAccess.readFile(KEY, "link.txt"))
                    .as("指向工作目录之外的链接必须被拒绝 —— 否则一个会话能读到另一个会话的文件")
                    .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                    .hasMessageContaining("逃逸")
                    .hasMessageContaining("拒绝访问");
        } finally {
            deleteRecursively(workspace);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    @DisplayName("真实路径边界：指向工作目录之内的符号链接必须被允许")
    void symlinkPointingInsideWorkspaceIsAllowed() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Path workspace = workspaceOf();
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("inner.txt"), INSIDE_CONTENT);
        try {
            createSymbolicLink(workspace.resolve("inner-link.txt"), workspace.resolve("inner.txt"));

            byte[] content = fileAccess.readFile(KEY, "inner-link.txt");

            assertThat(new String(content, StandardCharsets.UTF_8))
                    .as("指向工作目录内部的链接是合法用法 —— 真实路径校验不得误伤")
                    .isEqualTo(INSIDE_CONTENT);
        } finally {
            deleteRecursively(workspace);
        }
    }

    @Test
    @DisplayName("真实路径边界：产物投递不得把工作目录之外的内容带出去")
    void deliverArtifactRejectsSymlinkPointingOutsideWorkspace() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Path workspace = workspaceOf();
        Path outside = outsideTargetFile();
        Path target = Path.of(System.getProperty("java.io.tmpdir"),
                "host-deliver-" + System.nanoTime() + ".txt");
        Files.createDirectories(workspace);
        Files.writeString(outside, OUTSIDE_CONTENT);
        try {
            createSymbolicLink(workspace.resolve("link.txt"), outside);

            assertThatThrownBy(() -> fileAccess.deliverArtifact(KEY, "link.txt", target.toString()))
                    .as("产物投递同样必须拒绝越界链接 —— 否则外部内容被静默带出沙箱")
                    .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                    .hasMessageContaining("逃逸");
            assertThat(Files.exists(target))
                    .as("投递被拒绝后不得留下产物文件")
                    .isFalse();
        } finally {
            deleteRecursively(workspace);
            Files.deleteIfExists(outside);
            Files.deleteIfExists(target);
        }
    }

    @Test
    @DisplayName("真实路径边界：列举时越界链接被过滤，但其余文件仍可列举")
    void listFilesFiltersEscapingSymlinkWithoutFailing() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Path workspace = workspaceOf();
        Path outside = outsideTargetFile();
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("normal.txt"), INSIDE_CONTENT);
        Files.writeString(outside, OUTSIDE_CONTENT);
        try {
            createSymbolicLink(workspace.resolve("link.txt"), outside);

            List<String> files = fileAccess.listFiles(KEY);

            assertThat(files)
                    .as("越界链接条目必须被过滤 —— 列举结果只含真正可访问的文件")
                    .anyMatch(path -> path.endsWith("normal.txt"))
                    .noneMatch(path -> path.endsWith("link.txt"));
        } finally {
            deleteRecursively(workspace);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    @DisplayName("真实路径边界：工作目录不存在文件时报「不存在」而非「解析失败」")
    void missingFileReportsNotFoundRatherThanResolutionFailure() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Files.createDirectories(workspaceOf());
        try {
            assertThatThrownBy(() -> fileAccess.readFile(KEY, "missing.txt"))
                    .as("不存在的文件必须报「不存在」 —— 不得把业务错误包装成技术错误")
                    .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                    .hasMessageContaining("不存在");
        } finally {
            deleteRecursively(workspaceOf());
        }
    }

    @Test
    @DisplayName("真实路径边界：普通文件（无链接）不受影响")
    void ordinaryFileRemainsAccessible() throws IOException {
        HostDirectoryFileAccess fileAccess = new HostDirectoryFileAccess(WORKSPACE_PREFIX);
        Path workspace = workspaceOf();
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("plain.txt"), INSIDE_CONTENT);
        try {
            byte[] content = fileAccess.readFile(KEY, "plain.txt");

            assertThat(new String(content, StandardCharsets.UTF_8))
                    .as("普通文件必须照常可读 —— 真实路径校验不得误伤")
                    .isEqualTo(INSIDE_CONTENT);
        } finally {
            deleteRecursively(workspace);
        }
    }

    /**
     * 创建符号链接 —— 宿主不支持时<b>条件跳过</b>而非伪装通过。
     *
     * @param link   链接路径
     * @param target 目标路径
     */
    private static void createSymbolicLink(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException exception) {
            Assumptions.assumeTrue(false,
                    "宿主文件系统不支持符号链接，无法验证真实路径边界: " + exception.getMessage());
        }
    }

    /**
     * 返回被测沙箱的工作目录。
     *
     * @return 工作目录路径
     */
    private static Path workspaceOf() {
        return Path.of(System.getProperty("java.io.tmpdir"))
                .resolve(WORKSPACE_PREFIX + KEY.compositeId().replace('/', '-'));
    }

    /**
     * 返回工作目录之外的目标文件路径。
     *
     * @return 外部文件路径
     */
    private static Path outsideTargetFile() {
        return Path.of(System.getProperty("java.io.tmpdir"),
                "agent-platform-outside-target-" + System.nanoTime() + ".txt");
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
            stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 清理失败不影响测试结论。
                }
            });
        } catch (IOException ignored) {
            // 同上。
        }
    }
}
