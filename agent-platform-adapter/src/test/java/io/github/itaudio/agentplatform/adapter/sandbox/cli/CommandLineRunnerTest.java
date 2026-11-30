package io.github.itaudio.agentplatform.adapter.sandbox.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 命令行调用器的输出读取行为守护。
 *
 * <p><b>本测试防的是哪类缺陷</b>：子进程把大量诊断写 stderr 是常态
 * （{@code docker} / {@code kubectl} 尤甚）。若父进程<b>先读 stdout 到 EOF、
 * 再读 stderr</b>，则 stderr 写满管道缓冲区（Linux 约 64KB）后子进程阻塞，
 * 父进程卡在等 stdout EOF —— <b>互相等待，{@code run()} 永不返回</b>。
 *
 * <p><b>为什么这类缺陷此前无人发现</b>：既有测试全部用「输出很少」的子进程，
 * <b>全仓无一处构造大 stderr 输出</b>。管道缓冲区能装下小输出，
 * 于是顺序读两个流侥幸不炸 —— 缺陷只在生产环境的真实负载下才现形。
 *
 * <p><b>为什么必须有超时保护</b>：若修复前跑这个测试，{@code run()} 会真的挂死，
 * <b>整个构建卡住</b>。因此用 {@link Timeout} 注解 + 独立线程双重保护：
 * 线程被中断后，测试<b>失败</b>而不是无限等待。
 */
class CommandLineRunnerTest {

    /** 大 stderr 输出的字节数 —— 必须远超管道缓冲区（Linux 约 64KB）。 */
    private static final int LARGE_STDERR_BYTES = 256 * 1024;

    /**
     * 读取输出的等待上限（秒）。
     *
     * <p><b>为什么给得宽</b>：本用例要判定的不是「跑得快」，而是<b>有没有死锁</b> ——
     * 死锁的表现是<b>永不返回</b>，而不是「慢」。而这里每次都要<b>拉起一个 JVM 子进程</b>
     * （{@code java -cp ...}），在 CI 上还要与容器集成测试（Docker / Kafka / RocketMQ）
     * <b>并行抢资源</b> —— 子进程启动本身可能耗时数十秒。
     * 上限若定得太紧，<b>健康的一次运行也会被判成死锁</b>：这类「偶发失败」比真缺陷更难查 ——
     * 它会把与死锁毫无关系的负载波动，伪装成「并发实现有问题」。
     * 因此这里取一个<b>宽到足以容纳最坏负载、窄到足以在真死锁时收敛</b>的值。
     */
    private static final int READ_TIMEOUT_SECONDS = 120;

    /**
     * 整体超时（秒）—— 须<b>大于</b> {@link #READ_TIMEOUT_SECONDS}，
     * 让「子进程迟迟不返回」由内层的读取上限判定，而不是由外层的兜底上限抢先触发。
     */
    private static final int OVERALL_TIMEOUT_SECONDS = 180;

    /**
     * 调用器超时之后额外留给它收尾的宽限（秒）。
     *
     * <p><b>为什么需要宽限</b>：调用器在超时时还要<b>终止子进程并组装结果</b>，
     * 这需要时间。若外层的等待窗口与调用器自身的超时<b>完全相等</b>，
     * 外层会在调用器收尾完成前抢先判定「死锁」—— 把一次<b>正常的超时返回</b>
     * 误报成死锁。外层必须比内层<b>宽</b>，宽限部分即为「内层已超时、外层仍在等收尾」这段。
     */
    private static final int GRACE_SECONDS = 15;

    /**
     * 构造一条向 stderr 写大量输出的命令。
     *
     * <p><b>为什么用当前 JVM 而不是 {@code sh}</b>：本项目在 Windows 上开发，
     * {@code sh} 未必存在（Git Bash / WSL 不保证装）。
     * 而<b>运行测试的 JVM 必然存在</b> ——
     * 用它执行一段「向 stderr 写大量字节」的代码，
     * 既跨平台，又精确可控输出量。
     *
     * <p><b>为什么必须真的写 stderr</b>：这是本缺陷的触发条件 ——
     * 子进程把 stderr 写满管道缓冲区后阻塞。
     * 若测试只写 stdout，父进程先读 stdout 到 EOF 就能结束，
     * 缺陷根本不会现形。
     *
     * @return 命令列表
     */
    private static List<String> largeStderrCommand() {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(LargeStderrWriter.class.getName());
        command.add(String.valueOf(LARGE_STDERR_BYTES));
        return command;
    }

    /**
     * 向 stderr 写大量字节的辅助类 —— 以 {@code java} 进程运行。
     *
     * <p><b>为什么用 {@code System.err.write} 而不是 {@code print}</b>：
     * {@code print} 每次调用都做编码与换行，而我们需要的是
     * <b>纯粹的大量字节</b>，以便确定性地填满管道缓冲区。
     */
    public static final class LargeStderrWriter {

        /** 入口。 */
        private LargeStderrWriter() {
        }

        /**
         * 向 stderr 写出指定字节数的填充数据，然后退出。
         *
         * @param args 第一个参数为字节数
         * @throws Exception 写出失败时抛出
         */
        public static void main(String[] args) throws Exception {
            int totalBytes = args.length > 0 ? Integer.parseInt(args[0]) : 256 * 1024;
            byte[] chunk = new byte[1024];
            java.util.Arrays.fill(chunk, (byte) 'E');
            int written = 0;
            while (written < totalBytes) {
                System.err.write(chunk);
                written += chunk.length;
            }
            System.err.flush();
            System.out.println("done-on-stdout");
            System.out.flush();
        }
    }

    @Test
    @Timeout(OVERALL_TIMEOUT_SECONDS)
    @DisplayName("子进程写满 stderr 管道时 run() 必须在超时内返回（不得顺序读两流而死锁）")
    void runReturnsWhenChildFillsTheStderrPipe() throws Exception {
        CommandLineRunner runner = new CommandLineRunner();

        CommandLineRunner.Result result = executeWithDeadline(runner, largeStderrCommand());

        assertThat(result)
                .as("run() 必须在超时内返回 —— 顺序读 stdout/stderr 会在此处死锁")
                .isNotNull();
        assertThat(result.exitCode())
                .as("子进程正常退出")
                .isZero();
        assertThat(result.succeeded())
                .as("成败判定依据退出码，与输出混在哪个流无关")
                .isTrue();
        assertThat(result.output())
                .as("stdout 与 stderr 为合并流 —— 诊断信息必须能取到")
                .contains("done-on-stdout");
        assertThat(result.output().length())
                .as("合并流必须承载全部 stderr 内容（> 128KB）")
                .isGreaterThan(LARGE_STDERR_BYTES / 2);
    }

    @Test
    @Timeout(OVERALL_TIMEOUT_SECONDS)
    @DisplayName("runWithInput 在子进程写满 stderr 管道时同样不得死锁")
    void runWithInputReturnsWhenChildFillsTheStderrPipe() throws Exception {
        CommandLineRunner runner = new CommandLineRunner();

        CommandLineRunner.Result result = executeWithDeadline(
                runner, largeStderrCommand(), "stdin-payload");

        assertThat(result)
                .as("runWithInput() 必须在超时内返回")
                .isNotNull();
        assertThat(result.exitCode())
                .isZero();
        assertThat(result.output())
                .contains("done-on-stdout");
    }

    @Test
    @Timeout(OVERALL_TIMEOUT_SECONDS)
    @DisplayName("退出码非零时判定为失败 —— 合并流不影响成败语义")
    void nonZeroExitCodeStillMeansFailure() throws Exception {
        CommandLineRunner runner = new CommandLineRunner();

        CommandLineRunner.Result result = executeWithDeadline(
                runner, List.of(javaExecutable(), "-cp", System.getProperty("java.class.path"),
                        FailingWriter.class.getName()));

        assertThat(result.succeeded())
                .as("退出码非零必须判为失败")
                .isFalse();
        assertThat(result.exitCode()).isEqualTo(7);
        assertThat(result.output())
                .as("stderr 的诊断内容必须出现在合并输出里")
                .contains("boom");
    }

    /**
     * 返回当前 JVM 的可执行文件路径。
     *
     * @return java 可执行文件路径
     */
    private static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    /**
     * 向 stderr 写诊断信息并以非零退出码结束的辅助类。
     */
    public static final class FailingWriter {

        /** 目标退出码。 */
        private static final int EXIT_CODE = 7;

        /** 入口。 */
        private FailingWriter() {
        }

        /**
         * 写出诊断信息后以非零退出码结束。
         *
         * @param args 忽略
         * @throws Exception 写出失败时抛出
         */
        public static void main(String[] args) throws Exception {
            System.err.println("boom");
            System.err.flush();
            System.exit(EXIT_CODE);
        }
    }

    /**
     * 在带硬性截止时间的独立线程里执行命令 —— 死锁时线程被中断，测试失败而非挂死。
     *
     * @param runner  调用器
     * @param command 命令
     * @return 执行结果
     * @throws Exception 线程异常或超时时抛出
     */
    private static CommandLineRunner.Result executeWithDeadline(
            CommandLineRunner runner, List<String> command) throws Exception {
        return executeWithDeadline(runner, command, null);
    }

    /**
     * 在带硬性截止时间的独立线程里执行命令 —— 死锁时线程被中断，测试失败而非挂死。
     *
     * @param runner  调用器
     * @param command 命令
     * @param stdin   标准输入；{@code null} 表示无输入
     * @return 执行结果
     * @throws Exception 线程异常或超时时抛出
     */
    private static CommandLineRunner.Result executeWithDeadline(
            CommandLineRunner runner, List<String> command, String stdin) throws Exception {
        CommandLineRunner.Result[] holder = new CommandLineRunner.Result[1];
        Exception[] failure = new Exception[1];
        Thread worker = new Thread(() -> {
            try {
                holder[0] = stdin == null
                        ? runner.run(command, Duration.ofSeconds(READ_TIMEOUT_SECONDS))
                        : runner.runWithInput(
                                command, stdin, Duration.ofSeconds(READ_TIMEOUT_SECONDS));
            } catch (IOException exception) {
                failure[0] = exception;
            }
        }, "command-line-runner-test");
        worker.setDaemon(true);
        worker.start();
        // 等待窗口须比「调用器自身的超时」更宽 ——
        // 否则外层会先于内层的超时处理判定失败，把「调用器按契约超时返回」
        // 误报成「死锁」。内层超时会让调用器自行收尾（终止进程并返回超时结果），
        // 那正是本用例想验证的正常路径之一。
        worker.join(TimeUnit.SECONDS.toMillis(READ_TIMEOUT_SECONDS)
                + TimeUnit.SECONDS.toMillis(GRACE_SECONDS));
        if (worker.isAlive()) {
            // 死锁 —— 中断并让测试失败，而不是让整个构建卡住。
            worker.interrupt();
            throw new AssertionError(
                    "命令执行在 " + (READ_TIMEOUT_SECONDS + GRACE_SECONDS) + " 秒内未返回 —— "
                            + "父进程与子进程在 stdout/stderr 上互相等待（死锁）");
        }
        if (failure[0] != null) {
            throw failure[0];
        }
        return holder[0];
    }
}
