package io.github.itaudio.agentplatform.adapter.sandbox.cli;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * 命令行调用器装饰器 —— 记录每次 CLI 调用，供可断言性验证使用。
 *
 * <p><b>为什么不是测试替身</b>：本类把真实的 {@link CommandLineRunner} 包起来，
 * 记录命令但不替换执行 —— 生产路径同样可以透明启用，
 * 用来审计「策略参数是否真的落到了后端命令上」。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型。
 */
public class RecordingCommandLineRunner extends CommandLineRunner {

    /** 命令及参数的历史记录。 */
    private final java.util.List<List<String>> commands =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 被装饰的调用器。 */
    private final CommandLineRunner delegate;

    /**
     * 以真实调用器构造。
     *
     * @param delegate 被装饰的调用器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RecordingCommandLineRunner(CommandLineRunner delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("被装饰的命令行调用器不能为空");
        }
        this.delegate = delegate;
    }

    /**
     * 返回按调用顺序记录的全部命令。
     *
     * @return 命令历史不可变副本
     */
    public List<List<String>> commands() {
        return List.copyOf(commands);
    }

    /**
     * 返回最近一次命令；无调用时为空。
     *
     * @return 最近一次命令
     */
    public java.util.Optional<List<String>> lastCommand() {
        return commands.isEmpty()
                ? java.util.Optional.empty()
                : java.util.Optional.of(commands.get(commands.size() - 1));
    }

    @Override
    public Result run(List<String> command, Duration timeout) throws IOException {
        commands.add(List.copyOf(command));
        return delegate.run(command, timeout);
    }
}
