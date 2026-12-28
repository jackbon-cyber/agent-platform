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

    /** 进程结束后等待输出排空的宽限时间。 */
    private static final Duration DRAIN_TIMEOUT = Duration.ofSeconds(2);

    /** 超时使用的退出码（沿用 GNU timeout 的 124 约定，保持非负）。 */
    private static final int TIMEOUT_EXIT_CODE = 124;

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
        return collectResult(process, command, effectiveTimeout, null);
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
        return collectResult(process, command, effectiveTimeout, stdin);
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
     * 在总超时预算内读取合并输出并等待进程结束。
     *
     * <p><b>为什么必须把读取也纳入超时</b>：若先无期限地读到 EOF 再 {@code waitFor(timeout)}，
     * 当子进程挂起且不关闭输出流（如 docker daemon 半死、kubectl 网络黑洞）时，
     * 父进程会一直卡在 {@code read} 上，<b>超时机制根本没机会执行</b>。
     * 这里用后台读取线程 + 有界等待，超时即强制销毁进程并回收读取线程。
     *
     * @param process   已启动的进程
     * @param command   命令及参数（用于诊断信息）
     * @param timeout   总超时
     * @param stdin     标准输入；{@code null} 表示不写
     * @return 执行结果
     * @throws IOException 进程无法启动或读取失败时抛出
     */
    private static Result collectResult(
            Process process, List<String> command, Duration timeout, String stdin) throws IOException {
        // 若提供标准输入，先写入并关闭；子进程挂起不读 stdin 时同样受总超时约束。
        if (stdin != null) {
            try (java.io.OutputStream stream = process.getOutputStream()) {
                stream.write(stdin.getBytes(StandardCharsets.UTF_8));
                stream.flush();
            } catch (IOException exception) {
                process.destroyForcibly();
                throw exception;
            }
        } else {
            process.getOutputStream().close();
        }

        // 用独立守护线程消费合并流，使父线程可以对「读 + 等」整体设硬截止。
        StringBuilder builder = new StringBuilder();
        Thread reader = new Thread(() -> readOutput(process.getInputStream(), builder),
                "command-line-runner-output");
        reader.setDaemon(true);
        reader.start();

        boolean finished = false;
        try {
            long remainingNanos = timeout.toNanos();
            long deadline = System.nanoTime() + remainingNanos;
            while (true) {
                finished = process.waitFor(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos)),
                        TimeUnit.MILLISECONDS);
                if (finished) {
                    break;
                }
                remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0L) {
                    break;
                }
            }
            // 进程已结束但输出管道仍有残余时，给读取线程一个短暂的排空窗口。
            if (finished) {
                reader.join(DRAIN_TIMEOUT.toMillis());
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("命令执行被中断: " + String.join(" ", command), exception);
        } finally {
            if (!finished) {
                // 超时 → 强制终止进程，同时关闭输入流以解除读取线程的阻塞。
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (IOException ignored) {
                    // 进程销毁后流可能已关闭，无需额外处理。
                }
                reader.interrupt();
            }
        }
        synchronized (builder) {
            String output = builder.toString();
            if (!finished) {
                return new Result(TIMEOUT_EXIT_CODE, output, true);
            }
            return new Result(process.exitValue(), output, false);
        }
    }

    /**
     * 在后台消费进程的合并输出流。
     *
     * <p>由于启动时已合并 stderr 与 stdout，此处只需读取单一数据流。
     * 读取在独立线程进行，使父线程能对「等待 + 读取」整体施加超时；
     * 进程被强制销毁时关闭管道会使此线程正常退出。
     *
     * @param stream  合并输出流
     * @param builder 输出缓冲区
     */
    private static void readOutput(InputStream stream, StringBuilder builder) {
        try (InputStream input = stream) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                synchronized (builder) {
                    synchronized (builder) {
                    builder.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                }
                }
            }
        } catch (IOException exception) {
            // 进程被强制销毁时关闭管道属于预期（可能反复触发），不覆盖线程中断状态。
            Thread.currentThread().interrupt();
        }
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
