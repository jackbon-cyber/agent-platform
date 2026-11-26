package io.github.itaudio.agentplatform.e2e;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Maven 子进程执行器 —— §10 端到端验证的公共底座。
 *
 * <p><b>为什么必须真的起 Maven 子进程</b>：
 * §10.1 与 §10.2 的验收句是「真的能构建、真的能打包、真的能发布、真的能解析」。
 * 「能构建」不是靠断言 pom 里有那段 XML 就能证明的 ——
 * 必须是「装进仓库 → 另一个工程解析它 → 拿到内容」这条链路真的走通。
 * 只断言 pom 文本，会漏掉「构件类型写错」「坐标不一致」「内容没装进去」这类问题。
 *
 * <p><b>为什么串行</b>：本类被多个测试类共用，且它们都要写本地仓库。
 * 同一工作区严禁并发跑 Maven —— 并发会导致 {@code clean} 互相删 {@code target/classes}，
 * 产生「包不存在 / NoClassDefFound」的假失败。
 * 因此测试类之间不并行，且本模块的 Surefire 并行被显式关闭。
 */
final class MavenRunner {

    /** Maven 子进程的超时时间（分钟）。 */
    private static final int TIMEOUT_MINUTES = 30;

    private MavenRunner() {
    }

    /**
     * 运行 Maven 并返回结果。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标与参数
     * @return 执行结果
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    static Result run(Path workingDirectory, List<String> goals) throws IOException,
            InterruptedException {
        return run(workingDirectory, goals, Map.of());
    }

    /**
     * 运行 Maven 并返回结果 —— <b>可注入环境变量</b>。
     *
     * <p><b>为什么需要注入环境变量</b>：
     * {@code agent:deploy} 的发布凭据与平台令牌都从<b>环境变量</b>读取
     * （{@code <SERVER_ID>_USERNAME} / {@code <SERVER_ID>_PASSWORD}
     * 与 {@code platform.tokenEnv} 指定的变量）。
     * 端到端验证必须走这条<b>真实</b>通路 ——
     * 若绕过凭据解析，就等于没验证「发布」这一环的真实约束。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标与参数
     * @param environment 追加的环境变量
     * @return 执行结果
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    static Result run(Path workingDirectory, List<String> goals, Map<String, String> environment)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(mavenExecutable());
        command.addAll(goals);
        command.add("-B");
        // 串行：不并发 reactor —— 并发会互相删 target/classes。
        command.add("-T");
        command.add("1");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(workingDirectory.toFile());
        builder.redirectErrorStream(true);
        builder.environment().putAll(environment);
        Process process = builder.start();

        String output;
        try (var stream = process.getInputStream()) {
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        boolean finished = process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
            throw new IllegalStateException(
                    "Maven 构建超时（" + TIMEOUT_MINUTES + " 分钟）:\n" + output);
        }
        return new Result(process.exitValue(), output);
    }

    /**
     * 运行 Maven 并要求成功。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标与参数
     * @return 构建输出
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    static String runSuccessfully(Path workingDirectory, List<String> goals) throws IOException,
            InterruptedException {
        Result result = run(workingDirectory, goals);
        if (result.exitCode() != 0) {
            throw new IllegalStateException(
                    "Maven 构建失败（退出码 " + result.exitCode() + "）:\n" + result.output());
        }
        return result.output();
    }

    /**
     * 运行 Maven 并要求成功 —— <b>可注入环境变量</b>。
     *
     * @param workingDirectory 工作目录
     * @param goals Maven 目标与参数
     * @param environment 追加的环境变量
     * @return 构建输出
     * @throws IOException 命令执行失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    static String runSuccessfully(
            Path workingDirectory, List<String> goals, Map<String, String> environment)
            throws IOException, InterruptedException {
        Result result = run(workingDirectory, goals, environment);
        if (result.exitCode() != 0) {
            throw new IllegalStateException(
                    "Maven 构建失败（退出码 " + result.exitCode() + "）:\n" + result.output());
        }
        return result.output();
    }

    /**
     * 返回 Maven 可执行文件的路径。
     *
     * <p><b>为什么不能只写 {@code "mvn"}</b>：
     * {@link ProcessBuilder} 在 Windows 上<b>不解析 PATHEXT</b> ——
     * 它找的是字面名为 {@code mvn} 的文件，而 Windows 上真正可执行的是
     * {@code mvn.cmd}。不显式给出完整路径就会抛「系统找不到指定的文件」。
     *
     * @return 可执行文件路径
     */
    static String mavenExecutable() {
        String home = System.getProperty("maven.home");
        if (home != null && !home.isBlank()) {
            Path executable = Path.of(home, "bin", "mvn.cmd");
            if (Files.isRegularFile(executable)) {
                return executable.toAbsolutePath().toString();
            }
            Path unixExecutable = Path.of(home, "bin", "mvn");
            if (Files.isRegularFile(unixExecutable)) {
                return unixExecutable.toAbsolutePath().toString();
            }
        }
        // 回退：按 PATH 逐个目录找 mvn.cmd / mvn。
        String path = System.getenv("PATH");
        if (path != null) {
            for (String directory : path.split(java.io.File.pathSeparator)) {
                for (String name : List.of("mvn.cmd", "mvn", "mvn.bat")) {
                    Path candidate = Path.of(directory, name);
                    if (Files.isRegularFile(candidate)) {
                        return candidate.toAbsolutePath().toString();
                    }
                }
            }
        }
        return "mvn";
    }

    /**
     * Maven 执行结果。
     *
     * @param exitCode 退出码
     * @param output 输出全文
     */
    record Result(int exitCode, String output) {
    }
}
