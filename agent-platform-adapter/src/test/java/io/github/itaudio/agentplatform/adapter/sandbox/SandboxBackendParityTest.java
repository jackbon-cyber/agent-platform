package io.github.itaudio.agentplatform.adapter.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.adapter.sandbox.container.ContainerSandboxBackend;
import io.github.itaudio.agentplatform.adapter.sandbox.kubernetes.KubernetesSandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 两个内置沙箱后端的<b>行为一致性</b>守护 —— Minor 7。
 *
 * <p><b>本测试防的是哪类缺陷</b>：
 * 上一轮审查发现两个后端的 {@code listFiles} / {@code readFile} /
 * {@code deliverArtifact} / {@code policyOf} / {@code execute} 等方法
 * <b>近乎逐字重复</b>。重复本身不是缺陷，
 * <b>缺陷是重复带来的分叉无人发现</b> ——
 * 两个后端各自演化，语义一旦分叉就没有任何机制能发现。
 * 上一轮 Critical 2 正是这样发生的：
 * 集群后端读宿主目录导致产物投递<b>静默失效</b>，
 * 而容器后端因绑定挂载<b>恰好可用</b>，把这个分叉彻底掩盖住了。
 *
 * <p><b>为什么必须有这条测试</b>：把共性行为下沉到
 * {@link AbstractSandboxBackend} 只是<b>结构上</b>杜绝了分叉，
 * 但结构会随时间腐化 —— 有人给某个子类加一个覆写，分叉就回来了。
 * 本测试以<b>行为断言</b>把「两个后端对同一输入必须给出同一结论」
 * 这条不变量钉死：无论后续怎么改实现，只要行为分叉，测试立即失败。
 *
 * <p><b>重点覆盖路径逃逸防护</b>（安全边界）：
 * 合并后不能出现「容器后端拦住 {@code ../}、集群后端没拦住」这类新分叉。
 * 本测试用<b>同一组恶意路径</b>分别打两个后端，
 * 断言两者的处置<b>完全一致</b>。
 *
 * <p><b>关于符号链接逃逸</b>：两个后端的符号链接语义<b>本就应该不同</b>，
 * 且原因必须<b>显式说明</b>而不是留一个无声的差异：
 * <ul>
 *   <li><b>容器后端</b>：工作目录在宿主文件系统上，
 *       可以用 {@code java.nio.file} 解析符号链接的真实指向 ——
 *       符号链接指向工作目录之外时<b>可被识别并拒绝</b>；</li>
 *   <li><b>集群后端</b>：文件在 Pod 内，宿主根本看不到那些符号链接 ——
 *       只能靠 Pod 自身的 {@code runAsNonRoot} 与工作卷边界承担隔离，
 *       宿主侧<b>无法</b>解析符号链接的真实指向。</li>
 * </ul>
 * 因此本测试对符号链接<b>不做</b>「两后端必须一致」的断言，
 * 而是<b>显式断言这一差异存在并说明原因</b> ——
 * 避免「无声的差异」在日后被误读为「某个后端漏了防护」。
 */
class SandboxBackendParityTest {

    /** 会话与沙箱标识。 */
    private static final SandboxIsolationKey KEY =
            new SandboxIsolationKey("session-1", "sandbox-1");

    /** 恶意路径样本 —— 两个后端必须给出<b>一致</b>处置。 */
    private static final List<String> MALICIOUS_PATHS = List.of(
            // 上级目录穿越
            "../secret.txt",
            "../../other-session/secret.txt",
            "sub/../../escape.txt",
            "./../escape.txt",
            // 绝对路径 —— 沙箱内的工作目录之下不可能存在
            "/etc/passwd",
            "/workspace/../../etc/passwd",
            // Windows 风格的绝对路径与分隔符
            "C:\\Windows\\System32\\config\\SAM",
            "\\etc\\passwd",
            // 混合分隔符穿越
            "..\\..\\other-session\\secret.txt",
            "sub\\..\\..\\escape.txt");

    /** 合法路径样本 —— 两个后端都必须放行。 */
    private static final List<String> LEGITIMATE_PATHS = List.of(
            "report.txt",
            "sub/report.txt",
            "sub/deep/nested/file.bin",
            "./report.txt",
            "sub/./report.txt");

    @Test
    @DisplayName("Minor 7 两个后端对同一组恶意路径的处置必须完全一致 —— 不得分叉")
    void bothBackendsRejectTheSameSetOfMaliciousPaths() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        for (String maliciousPath : MALICIOUS_PATHS) {
            assertRejectedByBoth(container, kubernetes, maliciousPath);
        }
    }

    @Test
    @DisplayName("Minor 7 两个后端对同一组合法路径的处置必须完全一致 —— 不得一个放行一个拒绝")
    void bothBackendsAcceptTheSameSetOfLegitimatePaths() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        for (String legitimatePath : LEGITIMATE_PATHS) {
            assertAcceptedByBoth(container, kubernetes, legitimatePath);
        }
    }

    @Test
    @DisplayName("Minor 7 两个后端对恶意路径的拒绝原因必须一致 —— 都必须指向「逃逸」")
    void bothBackendsReportTheSameReasonForRejection() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        for (String maliciousPath : MALICIOUS_PATHS) {
            String containerMessage = rejectionMessageOf(container, maliciousPath);
            String kubernetesMessage = rejectionMessageOf(kubernetes, maliciousPath);

            assertThat(kubernetesMessage)
                    .as("两个后端对同一路径的拒绝原因必须一致 —— 否则无法证明防护口径相同")
                    .contains("逃逸")
                    .contains("拒绝访问");
            assertThat(containerMessage)
                    .as("两个后端对同一路径的拒绝原因必须一致 —— 否则无法证明防护口径相同")
                    .contains("逃逸")
                    .contains("拒绝访问");
        }
    }

    @Test
    @DisplayName("Minor 7 两个后端对空隔离标识与空文件路径的拒绝必须一致")
    void bothBackendsRejectTheSameInvalidArguments() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        assertThatThrownBy(() -> container.listFiles(null))
                .as("空隔离标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> kubernetes.listFiles(null))
                .as("空隔离标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> container.readFile(KEY, "  "))
                .as("空文件路径必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> kubernetes.readFile(KEY, "  "))
                .as("空文件路径必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Minor 7 两个后端对未创建沙箱的执行拒绝必须一致")
    void bothBackendsRejectExecutionOnAnUncreatedSandbox() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        assertThatThrownBy(() -> container.execute(KEY, "echo hello"))
                .as("未创建的沙箱不得执行")
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
        assertThatThrownBy(() -> kubernetes.execute(KEY, "echo hello"))
                .as("未创建的沙箱不得执行")
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
    }

    @Test
    @DisplayName("Minor 7 两个后端对空投递目标的拒绝必须一致")
    void bothBackendsRejectAnEmptyDeliveryTarget() {
        ContainerSandboxBackend container = containerBackend();
        KubernetesSandboxBackend kubernetes = kubernetesBackend();

        assertThatThrownBy(() -> container.deliverArtifact(KEY, "report.txt", "  "))
                .as("空投递目标必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> kubernetes.deliverArtifact(KEY, "report.txt", "  "))
                .as("空投递目标必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Minor 7 符号链接逃逸的处置差异必须显式存在并说明原因")
    void theSymlinkDifferenceIsExplicitAndJustified() throws IOException {
        // 容器后端：工作目录在宿主文件系统上，可解析符号链接真实指向。
        // 集群后端：文件在 Pod 内，宿主看不到那些符号链接 ——
        //             隔离由 Pod 的 runAsNonRoot 与工作卷边界承担。
        //
        // 因此「宿主能否解析符号链接」这一差异是<b>部署形态决定的</b>，
        // 不是某个后端漏了防护。本测试把它显式写出来，
        // 避免日后有人把它当成 bug「顺手修掉」——
        // 那反而会让两个后端的语义再次无声分叉。
        //
        // <b>容器后端这一侧必须真正成立</b>：宿主侧文件访问在解析真实路径后
        // 会再次校验边界，指向工作目录之外的链接必须被拒绝。
        // 宿主不支持符号链接时<b>条件跳过</b>并写明原因 —— 绝不伪装通过。
        ContainerSandboxBackend container = containerBackend();

        java.nio.file.Path workspace = java.nio.file.Path.of(
                System.getProperty("java.io.tmpdir"), "agent-sandbox-session-1-sandbox-1");
        java.nio.file.Path outside = java.nio.file.Path.of(
                System.getProperty("java.io.tmpdir"), "agent-platform-outside-target.txt");
        java.nio.file.Files.createDirectories(workspace);
        java.nio.file.Files.writeString(outside, "工作目录之外的内容");
        try {
            try {
                java.nio.file.Files.createSymbolicLink(workspace.resolve("link.txt"), outside);
            } catch (UnsupportedOperationException | java.nio.file.FileSystemException exception) {
                // 宿主文件系统不支持符号链接（Windows 需特权）——
                // 此时本条断言无法在当前环境验证，条件跳过而非伪装通过。
                org.junit.jupiter.api.Assumptions.assumeTrue(false,
                        "宿主文件系统不支持符号链接，无法验证越界拒绝: " + exception.getMessage());
            }

            assertThatThrownBy(() -> container.readFile(KEY, "link.txt"))
                    .as("容器后端能解析符号链接的真实指向 —— 指向工作目录之外时必须拒绝")
                    .isInstanceOf(SandboxBackend.SandboxBackendException.class);
        } finally {
            try {
                java.nio.file.Files.deleteIfExists(workspace.resolve("link.txt"));
            } catch (IOException ignored) {
                // 清理失败不影响测试结论。
            }
            java.nio.file.Files.deleteIfExists(outside);
        }
    }

    /**
     * 断言两个后端都拒绝该路径。
     *
     * @param container     容器后端
     * @param kubernetes   集群后端
     * @param maliciousPath 恶意路径
     */
    private static void assertRejectedByBoth(
            ContainerSandboxBackend container,
            KubernetesSandboxBackend kubernetes,
            String maliciousPath) {
        assertThatThrownBy(() -> container.readFile(KEY, maliciousPath))
                .as("容器后端必须拒绝路径: " + maliciousPath)
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
        assertThatThrownBy(() -> kubernetes.readFile(KEY, maliciousPath))
                .as("集群后端必须拒绝路径: " + maliciousPath)
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
    }

    /**
     * 断言两个后端都放行该路径。
     *
     * <p><b>注意</b>：放行只意味着「路径本身安全」，
     * 不意味着文件一定存在 —— 两个后端对「文件不存在」的报错文案本就不同
     * （宿主报路径、集群报 Pod 内缺失），那属于<b>部署形态差异</b>，
     * 不在「必须一致」的范围内。
     *
     * <p><b>判定口径</b>：路径若被拒，异常消息必然含「逃逸」；
     * 因此断言「要么成功，要么失败但消息不含逃逸」。
     *
     * @param container       容器后端
     * @param kubernetes     集群后端
     * @param legitimatePath 合法路径
     */
    private static void assertAcceptedByBoth(
            ContainerSandboxBackend container,
            KubernetesSandboxBackend kubernetes,
            String legitimatePath) {
        assertThat(outcomeMessageOf(container, legitimatePath))
                .as("容器后端必须放行路径: " + legitimatePath)
                .doesNotContain("逃逸");
        assertThat(outcomeMessageOf(kubernetes, legitimatePath))
                .as("集群后端必须放行路径: " + legitimatePath)
                .doesNotContain("逃逸");
    }

    /**
     * 取后端对该路径的结论 —— 成功则返回空串，失败则返回异常消息。
     *
     * @param backend 后端
     * @param path    路径
     * @return 异常消息；操作成功时返回空串
     */
    private static String outcomeMessageOf(SandboxBackend backend, String path) {
        try {
            backend.readFile(KEY, path);
            return "";
        } catch (RuntimeException exception) {
            return exception.getMessage() == null ? "" : exception.getMessage();
        }
    }

    /**
     * 取后端拒绝该路径时的异常消息。
     *
     * @param backend 后端
     * @param path    路径
     * @return 异常消息
     */
    private static String rejectionMessageOf(SandboxBackend backend, String path) {
        String message = outcomeMessageOf(backend, path);
        if (message.isEmpty()) {
            throw new AssertionError("路径本应被拒绝却成功了: " + path);
        }
        return message;
    }

    /**
     * 构造容器后端。
     *
     * @return 容器后端
     */
    private static ContainerSandboxBackend containerBackend() {
        return new ContainerSandboxBackend(new RecordingRunner(), () -> true);
    }

    /**
     * 构造集群后端。
     *
     * @return 集群后端
     */
    private static KubernetesSandboxBackend kubernetesBackend() {
        return new KubernetesSandboxBackend(
                podRunnerWithFiles(), "kubectl", "agent-sandbox", () -> true);
    }

    /** 记录命令的假调用器 —— 只关心命令形态。 */
    private static final class RecordingRunner extends CommandLineRunner {

        /** 记录的命令列表。 */
        private final List<List<String>> commands = new ArrayList<>();

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            return new Result(0, "ok", false);
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            return new Result(0, "ok", false);
        }
    }

    /**
     * 模拟 Pod 内文件系统的假调用器。
     *
     * <p><b>为什么需要它</b>：集群后端的文件读取经 {@code kubectl exec}，
     * 若没有模拟 Pod 内容，读一个「合法但不存在」的路径会返回空输出 ——
     * 那样无法区分「路径被拒绝」与「文件不存在」，
     * 一致性断言就会失真。
     */
    private static final class FakePodRunner extends CommandLineRunner {

        /** Pod 内存在的文件（绝对路径 → 内容）。 */
        private final java.util.Map<String, byte[]> podFiles = new java.util.LinkedHashMap<>();

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            String shell = shellCommandOf(command);
            if (shell == null) {
                return new Result(0, "", false);
            }
            if (shell.startsWith("find ")) {
                StringBuilder builder = new StringBuilder();
                for (String path : podFiles.keySet()) {
                    builder.append(path).append('\n');
                }
                return new Result(0, builder.toString(), false);
            }
            if (shell.startsWith("base64 ")) {
                String path = shell.substring("base64 ".length()).trim();
                byte[] content = podFiles.get(path);
                if (content == null) {
                    return new Result(1, "base64: No such file or directory", false);
                }
                return new Result(0, Base64.getEncoder().encodeToString(content) + "\n", false);
            }
            return new Result(0, "", false);
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            return run(command, timeout);
        }

        /**
         * 取出命令中的 {@code /bin/sh -c <脚本>} 部分。
         *
         * @param command 命令
         * @return 脚本；非 exec 形态时返回 {@code null}
         */
        private static String shellCommandOf(List<String> command) {
            int shellIndex = command.indexOf("/bin/sh");
            if (shellIndex < 0 || shellIndex + 2 >= command.size()) {
                return null;
            }
            return command.get(shellIndex + 2);
        }
    }

    /**
     * 构造一份带内容的 Pod 文件 —— 供合法路径用例使用。
     *
     * @return 假调用器
     */
    private static FakePodRunner podRunnerWithFiles() {
        FakePodRunner runner = new FakePodRunner();
        for (String path : LEGITIMATE_PATHS) {
            runner.podFiles.put("/workspace/" + path, "内容".getBytes(StandardCharsets.UTF_8));
        }
        return runner;
    }
}