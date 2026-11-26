package io.github.itaudio.agentplatform.adapter.sandbox.kubernetes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.sandbox.cli.CommandLineRunner;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 编排集群后端「文件操作必须经 kubectl exec」的守护。
 *
 * <p><b>本测试防的是哪类缺陷</b>：集群后端的工作区是 Pod 内的 {@code emptyDir} 工作卷，
 * <b>它不存在于宿主文件系统上</b>。若后端像容器后端那样在宿主上按路径读文件，
 * 读到的会是宿主临时目录下<b>永远为空的同名前缀目录</b>：
 * <ul>
 *   <li>{@code listFiles} 恒返回空列表；</li>
 *   <li>{@code readFile} 恒抛「不存在」；</li>
 *   <li>{@code deliverArtifacts} 恒返回空列表。</li>
 * </ul>
 * 结果是<b>产物投递在生产后端上整体静默失效</b> ——
 * 而容器后端因绑定挂载恰好可用，<b>把这个分叉彻底掩盖住了</b>。
 *
 * <p><b>本测试如何反证</b>：用<b>会真的执行</b>的假 kubectl 脚本
 * （把收到的命令与参数记录到文件），断言 K8s 后端的文件操作落到
 * {@code kubectl exec ...} 形态，且命令里<b>不含宿主临时目录路径</b>。
 * 若后端退回宿主 {@code Files.*} 路径逻辑，命令记录里根本不会出现 {@code exec}，
 * 断言立即失败。
 */
class KubernetesSandboxBackendFileAccessTest {

    /** 工作负载名前缀 —— 与被测后端保持一致。 */
    private static final String POD_PREFIX = "agent-sandbox-";

    /** 构造一份策略。 */
    private static SandboxPolicy policy() {
        return new SandboxPolicy(
                1.5d,
                768,
                1536,
                90,
                0,
                SandboxPolicy.Isolation.CONTAINER,
                Set.of("registry.example.com/team/app:1.0"),
                SandboxPolicy.LeaseWaitPolicy.WAIT,
                5,
                Set.of("/artifacts"));
    }

    /**
     * 记录命令的假调用器 —— 模拟 Pod 内的文件系统。
     *
     * <p><b>为什么不用纯记录器</b>：纯记录器只能断言命令形态，
     * 但无法证明「命令形态正确时结果确实可用」。
     * 这里让假调用器对 {@code find} / {@code base64} / {@code cat} 返回
     * <b>固定的 Pod 内文件内容</b>，从而能端到端验证
     * 「列举 → 读取 → 投递」这条链路在集群后端上真正打通。
     */
    private static final class FakeKubectlRunner extends CommandLineRunner {

        /** 记录的命令列表。 */
        private final List<List<String>> commands = new ArrayList<>();

        /** Pod 内存在的文件（绝对路径 → 内容）。 */
        private final java.util.Map<String, byte[]> podFiles = new java.util.LinkedHashMap<>();

        /** 标准输入记录。 */
        private final List<String> stdins = new ArrayList<>();

        @Override
        public Result run(List<String> command, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            String shell = shellCommandOf(command);
            if (shell == null) {
                return new Result(0, "", false);
            }
            return executeShell(shell);
        }

        @Override
        public Result runWithInput(
                List<String> command, String stdin, java.time.Duration timeout) throws IOException {
            commands.add(List.copyOf(command));
            stdins.add(stdin);
            String shell = shellCommandOf(command);
            if (shell == null) {
                return new Result(0, "", false);
            }
            return executeShell(shell);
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

        /**
         * 模拟 Pod 内的 shell —— 只实现本测试用到的三条命令。
         *
         * @param script 脚本
         * @return 执行结果
         */
        private Result executeShell(String script) {
            if (script.startsWith("find ")) {
                StringBuilder builder = new StringBuilder();
                for (String path : podFiles.keySet()) {
                    builder.append(path).append('\n');
                }
                return new Result(0, builder.toString(), false);
            }
            if (script.startsWith("base64 ")) {
                String path = script.substring("base64 ".length()).trim();
                byte[] content = podFiles.get(path);
                if (content == null) {
                    // 文件不存在 —— 真实 base64 会失败，退出码非零。
                    return new Result(1, "base64: No such file or directory", false);
                }
                return new Result(
                        0, Base64.getEncoder().encodeToString(content) + "\n", false);
            }
            if (script.startsWith("cat ")) {
                String path = script.substring("cat ".length()).trim();
                byte[] content = podFiles.get(path);
                if (content == null) {
                    return new Result(1, "cat: No such file or directory", false);
                }
                return new Result(
                        0, new String(content, StandardCharsets.ISO_8859_1), false);
            }
            return new Result(0, "", false);
        }

        /** 返回最近一条命令。 */
        List<String> lastCommand() {
            return commands.get(commands.size() - 1);
        }
    }

    @Test
    @DisplayName("5.12 文件列举必须落到 kubectl exec —— 不得读宿主目录")
    void listFilesGoesThroughKubectlExec() {
        FakeKubectlRunner runner = new FakeKubectlRunner();
        runner.podFiles.put("/workspace/report.txt", "内容".getBytes(StandardCharsets.UTF_8));
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        List<String> files = backend.listFiles(key);

        assertThat(runner.lastCommand())
                .as("文件列举必须经 kubectl exec 在 Pod 内完成 —— Pod 内文件不在宿主上")
                .contains("exec")
                .contains(POD_PREFIX + "session-1-sandbox-1");
        assertThat(files)
                .as("列举结果必须来自 Pod 内的工作卷")
                .contains("/workspace/report.txt");
        assertThat(runner.lastCommand().toString())
                .as("命令里不得出现宿主临时目录路径 —— 那说明仍在走宿主 Files.* 逻辑")
                .doesNotContain(System.getProperty("java.io.tmpdir"));
    }

    @Test
    @DisplayName("5.12 文件读取必须落到 kubectl exec 的 cat/base64 —— 不得读宿主目录")
    void readFileGoesThroughKubectlExec() {
        FakeKubectlRunner runner = new FakeKubectlRunner();
        runner.podFiles.put("/workspace/report.txt", "报告内容".getBytes(StandardCharsets.UTF_8));
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        byte[] content = backend.readFile(key, "report.txt");

        assertThat(runner.lastCommand())
                .as("文件读取必须经 kubectl exec 在 Pod 内完成")
                .contains("exec");
        assertThat(runner.lastCommand().toString())
                .as("读取命令必须是 Pod 内的 base64/cat，而不是宿主路径")
                .contains("base64");
        assertThat(new String(content, StandardCharsets.UTF_8))
                .as("读到的必须是 Pod 内的文件内容")
                .isEqualTo("报告内容");
    }

    @Test
    @DisplayName("5.12 产物投递必须经 kubectl exec 取内容 —— 不得复制宿主文件")
    void deliverArtifactGoesThroughKubectlExec() throws IOException {
        FakeKubectlRunner runner = new FakeKubectlRunner();
        byte[] payload = "产物字节".getBytes(StandardCharsets.UTF_8);
        runner.podFiles.put("/workspace/artifact.bin", payload);
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        java.nio.file.Path target = java.nio.file.Path.of(
                System.getProperty("java.io.tmpdir"),
                "k8s-deliver-" + System.nanoTime() + ".bin");
        try {
            backend.deliverArtifact(key, "artifact.bin", target.toString());

            assertThat(runner.lastCommand())
                    .as("投递必须经 kubectl exec 从 Pod 内取内容")
                    .contains("exec")
                    .contains("-i");
            assertThat(java.nio.file.Files.readAllBytes(target))
                    .as("投递到宿主的内容必须与 Pod 内文件一致")
                    .isEqualTo(payload);
        } finally {
            java.nio.file.Files.deleteIfExists(target);
        }
    }

    @Test
    @DisplayName("5.12 Pod 内不存在的文件必须明确报「不存在」—— 不得静默返回空")
    void missingFileFailsLoudly() {
        FakeKubectlRunner runner = new FakeKubectlRunner();
        KubernetesSandboxBackend backend =
                new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        backend.create(key, "registry.example.com/team/app:1.0", policy());

        assertThatThrownBy(() -> backend.readFile(key, "missing.txt"))
                .as("Pod 内不存在该文件时必须明确失败 —— 静默返回空会让投递整体失效")
                .isInstanceOf(SandboxBackend.SandboxBackendException.class);
    }

    @Test
    @DisplayName("5.12 kubectl 不可用时后端不可用且给出可诊断消息 —— 不得假装成功")
    void unavailableKubectlFailsLoudlyWithDiagnosticMessage() {
        FakeKubectlRunner runner = new FakeKubectlRunner();
        KubernetesSandboxBackend backend = new KubernetesSandboxBackend(
                runner, "kubectl", "agent-sandbox", () -> true, executable -> false);

        assertThat(backend.available())
                .as("kubectl 不可用时后端必须报告不可用")
                .isFalse();

        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
        assertThatThrownBy(() -> backend.listFiles(key))
                .as("kubectl 不可用时文件操作必须明确失败并可诊断")
                .isInstanceOf(SandboxBackend.SandboxBackendException.class)
                .hasMessageContaining("kubectl")
                .hasMessageContaining("PATH");
    }

    @Test
    @DisplayName("5.12 宿主临时目录下的同名目录不得被当作 Pod 工作区读取")
    void hostDirectoryWithTheSameNameIsNotThePodWorkspace() throws IOException {
        // 复现修复前的失效形态：宿主临时目录下存在同名目录，
        // 但里面没有 Pod 内的文件 —— 修复前 listFiles 会读它，修复后必须走 kubectl exec。
        java.nio.file.Path decoy = java.nio.file.Path.of(
                System.getProperty("java.io.tmpdir"),
                POD_PREFIX + "session-1-sandbox-1");
        java.nio.file.Files.createDirectories(decoy);
        java.nio.file.Files.writeString(decoy.resolve("decoy.txt"), "宿主上的诱饵文件");
        try {
            FakeKubectlRunner runner = new FakeKubectlRunner();
            runner.podFiles.put("/workspace/real.txt", "Pod 内真文件".getBytes(StandardCharsets.UTF_8));
            KubernetesSandboxBackend backend =
                    new KubernetesSandboxBackend(runner, "kubectl", "agent-sandbox", () -> true);
            SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");
            backend.create(key, "registry.example.com/team/app:1.0", policy());

            List<String> files = backend.listFiles(key);

            assertThat(files)
                    .as("列举结果必须来自 Pod 内，而不是宿主上的同名诱饵目录")
                    .containsExactly("/workspace/real.txt")
                    .doesNotContain(decoy.resolve("decoy.txt").toString());
        } finally {
            try (var stream = java.nio.file.Files.walk(decoy)) {
                stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        java.nio.file.Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 清理失败不影响测试结论。
                    }
                });
            }
        }
    }
}
