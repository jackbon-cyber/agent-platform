package io.github.itaudio.agentplatform.adapter.sandbox.cli;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 命令行调用器 —— 以 {@link ProcessBuilder} 调用外部 CLI（{@code docker} / {@code kubectl}）。
 *
 * <p><b>为什么用 CLI 而不是 SDK</b>（环境约束）：
 * 内网 Maven 拉不到 Docker Java SDK / K8s client 这类庞大构件，
 * 而 CLI 调用已能覆盖「创建 / 执行 / 销毁 / 传文件」的全部需要。
 * 它同时保证 adapter 的公开 API 上不出现任何第三方类型。
 *
 * <p><b>超时终止</b>：{@link #run} 支持超时 —— 超时则<b>强制销毁</b>进程，
 * 这就是沙箱「执行超时被终止回收」的执行层保障。
 *
 * <p><b>输出为 stdout 与 stderr 的合并流</b>（死锁防护）：
 * 子进程把大量诊断写 stderr 是常态（{@code docker} / {@code kubectl} 尤甚）。
 * 若先读 stdout 到 EOF、再读 stderr，则 stderr 写满管道缓冲区后子进程阻塞，
 * 父进程卡在等 stdout EOF —— <b>互相等待，{@code run()} 永不返回</b>。
 * 更糟的是 {@code waitFor} 的超时在这之后，超时机制救不了，线程池被占死。
 * 因此本类统一以 {@link ProcessBuilder#redirectErrorStream(boolean)} 合并两流，
 * 单次读取即可拿到全部输出 —— <b>彻底消除该死锁</b>。
 * 代价是错误输出混进 stdout；但成败判定依据是<b>退出码</b>而非流归属，
 * 诊断信息混在一起反而更利于定位，故此代价可接受。
 *
 * <p><b>可继承</b>：本类<b>刻意不声明为 final</b> ——
 * 测试需以继承方式记录命令（而非起真实 docker / kubectl），
 * 才能在无容器、无集群的环境里验证「参数是否真实落到命令上」。
 * 继承只用于测试替身，生产代码直接 new 本类。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型。
 */
public class CommandLineRunner {

    /** 单次命令的默认超时。 */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    /** 命令执行结果。 */
    public record Result(int exitCode, String output, boolean timedOut) {

        /**
         * 判断命令是否成功。
         *
         * @return 未超时且退出码为零时返回 {@code true}
         */
        public boolean succeeded() {
            return !timedOut && exitCode == 0;
        }
    }

    /**
     * 执行一条命令并等待其结束。
     *
     * @param command 命令及参数；不可为空
     * @param timeout 超时；{@code null} 表示用默认超时
     * @return 执行结果
     * @throws IOException 进程无法启动时抛出
     */
    public Result run(List<String> command, Duration timeout) throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        Duration effectiveTimeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        Process process = startProcess(command);
        String output = readOutput(process);
        boolean finished;
        try {
            finished = process.waitFor(effectiveTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("命令执行被中断: " + String.join(" ", command), exception);
        }
        if (!finished) {
            // 超时 → 强制终止进程。
            // 退出码用 124（GNU timeout 对超时的约定），保持非负 ——
            // 上层的执行结果契约要求退出码非负，超时由 timedOut 标志承载。
            process.destroyForcibly();
            return new Result(124, output, true);
        }
        return new Result(process.exitValue(), output, false);
    }

    /**
     * 执行一条命令并把标准输入喂给它。
     *
     * @param command 命令及参数；不可为空
     * @param stdin   标准输入内容；{@code null} 表示无输入
     * @param timeout 超时；{@code null} 表示用默认超时
     * @return 执行结果
     * @throws IOException 进程无法启动时抛出
     */
    public Result runWithInput(List<String> command, String stdin, Duration timeout) throws IOException {
        if (command == null || command.isEmpty()) {
            throw new IllegalArgumentException("命令不能为空");
        }
        Duration effectiveTimeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        Process process = startProcess(command);
        try (java.io.OutputStream output = process.getOutputStream()) {
            if (stdin != null) {
                output.write(stdin.getBytes(StandardCharsets.UTF_8));
            }
            output.flush();
        } catch (IOException exception) {
            process.destroyForcibly();
            throw exception;
        }
        String output = readOutput(process);
        boolean finished;
        try {
            finished = process.waitFor(effectiveTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("命令执行被中断: " + String.join(" ", command), exception);
        }
        if (!finished) {
            process.destroyForcibly();
            return new Result(124, output, true);
        }
        return new Result(process.exitValue(), output, false);
    }

    /**
     * 启动子进程 —— <b>stderr 与 stdout 合并</b>。
     *
     * <p><b>为什么必须合并</b>：顺序读两个流会在子进程 stderr 写满管道缓冲区时
     * 形成互等死锁（详见类注释）。合并后只有一个流需要被消费，
     * 子进程无论往哪个流写都不会阻塞。
     *
     * @param command 命令及参数
     * @return 已启动的进程
     * @throws IOException 进程无法启动时抛出
     */
    private static Process startProcess(List<String> command) throws IOException {
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
    }

    /**
     * 读取进程的合并输出。
     *
     * <p>由于启动时已合并 stderr 与 stdout，此处只需读取单一数据流 —
     * 一次读到 EOF 即拿到全部输出，不会与子进程互相等待。
     *
     * @param process 进程
     * @return 输出文本
     * @throws IOException 读取失败时抛出
     */
    private static String readOutput(Process process) throws IOException {
        StringBuilder builder = new StringBuilder();
        try (InputStream stream = process.getInputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.read(buffer)) >= 0) {
                builder.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
            }
        }
        return builder.toString();
    }

    /**
     * 构造一条命令的参数列表。
     *
     * @param executable 可执行文件名
     * @param arguments  参数
     * @return 参数列表
     */
    public static List<String> command(String executable, String... arguments) {
        List<String> command = new ArrayList<>();
        command.add(executable);
        for (String argument : arguments) {
            command.add(argument);
        }
        return command;
    }
}
