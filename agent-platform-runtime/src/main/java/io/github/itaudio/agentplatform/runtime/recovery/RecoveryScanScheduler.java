package io.github.itaudio.agentplatform.runtime.recovery;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallScanner;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 恢复扫描调度器 —— 让「扫描」从能被调用变成真的会发生。
 *
 * <p><b>为什么需要它</b>：{@link StaleCallScanner} 只回答「有哪些调用需要谁来过问」，
 * 但它自己不会被任何人调用。没有调度，卡住的调用永远不会被发现，
 * 恢复能力等于零。
 *
 * <p><b>它仍然不重放</b>：调度只负责「按节奏扫描并把结果交出去」。
 * 自动重放是否安全取决于外部世界（对方到底收到没有），
 * 那是查证器与人的判断。把重放藏进后台循环，
 * 就是让「可能重复扣费」的决定发生在一个没人看着的地方。
 * 因此本类把扫描结果交给调用方提供的处置器，由它决定下一步。
 *
 * <p><b>可关闭是硬性要求</b>：扫描是后台线程，不能被关闭就意味着
 * 测试无法收尾、部署无法在维护时停下它。
 *
 * <p><b>单线程而不是线程池</b>：扫描是低频的巡检，
 * 两轮之间必须严格串行（上一轮没跑完就开下一轮，会让同一批调用被重复处置）。
 */
public final class RecoveryScanScheduler implements AutoCloseable {

    /** 默认扫描间隔（秒）。 */
    public static final long DEFAULT_INTERVAL_SECONDS = 60L;

    /** 默认每类扫描上限。 */
    public static final int DEFAULT_SCAN_LIMIT = 100;

    /** 调度器线程名前缀。 */
    private static final String THREAD_NAME = "recovery-scan";

    /** 扫描器。 */
    private final StaleCallScanner scanner;

    /** 扫描结果的处置器。 */
    private final Consumer<ScanRound> roundHandler;

    /** 时钟。 */
    private final Clock clock;

    /** 每类扫描上限。 */
    private final int scanLimit;

    /** 调度线程。 */
    private final ScheduledExecutorService executor;

    /** 完成的扫描轮数。 */
    private final AtomicLong completedRounds = new AtomicLong();

    /** 上一轮失败的原因；从未失败或最近一轮成功时为空。 */
    private volatile String lastFailure;

    /**
     * 构造调度器（未启动）。
     *
     * @param scanner      扫描器；不可为 {@code null}
     * @param roundHandler 扫描结果的处置器；不可为 {@code null}
     * @param clock        时钟；为 {@code null} 时使用 UTC 系统时钟
     * @param scanLimit    每类扫描上限；必须为正
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public RecoveryScanScheduler(
            StaleCallScanner scanner, Consumer<ScanRound> roundHandler, Clock clock, int scanLimit) {
        if (scanner == null) {
            throw new IllegalArgumentException("扫描器不能为空");
        }
        if (roundHandler == null) {
            throw new IllegalArgumentException("扫描结果处置器不能为空");
        }
        if (scanLimit <= 0) {
            throw new IllegalArgumentException("扫描上限必须为正: " + scanLimit);
        }
        this.scanner = scanner;
        this.roundHandler = roundHandler;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.scanLimit = scanLimit;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME);
            // 守护线程：调度器忘了关闭也不该阻止进程退出。
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 按给定间隔启动周期扫描。
     *
     * <p><b>首轮立即执行</b>：等待一个完整间隔才第一次扫描，
     * 意味着重启后的第一分钟内卡住的调用仍然没人管。
     *
     * @param intervalSeconds 扫描间隔（秒）；必须为正
     * @return 本调度器（便于链式调用）
     * @throws IllegalArgumentException 间隔非正时抛出
     * @throws IllegalStateException    已关闭时抛出
     */
    public RecoveryScanScheduler start(long intervalSeconds) {
        if (intervalSeconds <= 0) {
            throw new IllegalArgumentException("扫描间隔必须为正: " + intervalSeconds);
        }
        if (executor.isShutdown()) {
            throw new IllegalStateException("调度器已关闭，不能重新启动");
        }
        executor.scheduleWithFixedDelay(
                this::runRoundSafely, 0L, intervalSeconds, TimeUnit.SECONDS);
        return this;
    }

    /**
     * 立即执行一轮扫描（同步）。
     *
     * <p>供运维手动触发与测试使用 —— 不依赖调度线程的时序。
     *
     * @return 本轮结果
     * @throws IllegalStateException 已关闭时抛出
     */
    public ScanRound runOnce() {
        if (executor.isShutdown()) {
            throw new IllegalStateException("调度器已关闭，不能执行扫描");
        }
        return executeRound();
    }

    /**
     * 已完成的扫描轮数。
     *
     * @return 轮数
     */
    public long completedRounds() {
        return completedRounds.get();
    }

    /**
     * 上一轮失败的原因。
     *
     * <p><b>失败不静默</b>：后台线程里的异常若被吞掉，
     * 调度看起来还在跑，实际每轮都失败 —— 那是最难发现的一种坏。
     *
     * @return 失败原因；最近一轮成功或从未运行时为空
     */
    public Optional<String> lastFailure() {
        return Optional.ofNullable(lastFailure);
    }

    /**
     * 调度线程里的一轮 —— 异常被记录后吞掉，避免调度被终止。
     */
    private void runRoundSafely() {
        try {
            executeRound();
        } catch (RuntimeException failure) {
            // 记录而非抛出：抛出会让 scheduleWithFixedDelay 停止后续轮次。
            lastFailure = failure.getClass().getSimpleName() + ": " + failure.getMessage();
        }
    }

    /**
     * 执行一轮扫描并把结果交给处置器。
     *
     * @return 本轮结果
     */
    private ScanRound executeRound() {
        Instant now = clock.instant();
        StaleCallScanner.ScanResult result = scanner.scan(now, scanLimit);
        Map<StaleCallKind, List<ToolCallRecord>> grouped = new EnumMap<>(StaleCallKind.class);
        for (StaleCallKind kind : StaleCallKind.values()) {
            grouped.put(kind, result.of(kind));
        }
        ScanRound round = new ScanRound(now, grouped, result.scanned(), result.truncated());
        roundHandler.accept(round);
        completedRounds.incrementAndGet();
        lastFailure = null;
        return round;
    }

    /**
     * 关闭调度器。
     *
     * <p>等待正在跑的一轮结束（最多 {@value #SHUTDOWN_WAIT_SECONDS} 秒），
     * 而不是直接中断它 —— 中断可能让处置器留在半途。
     */
    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** 关闭时等待正在跑的一轮结束的秒数。 */
    private static final long SHUTDOWN_WAIT_SECONDS = 10L;

    /**
     * 一轮扫描的结果。
     *
     * @param scannedAt 扫描时刻
     * @param grouped   按类别分组的调用
     * @param scanned   扫描条数
     * @param truncated 是否触到上限（还有积压）
     */
    public record ScanRound(
            Instant scannedAt,
            Map<StaleCallKind, List<ToolCallRecord>> grouped,
            int scanned,
            boolean truncated) {

        /**
         * 构造并冻结分组。
         */
        public ScanRound {
            if (scannedAt == null) {
                throw new IllegalArgumentException("扫描时刻不能为空");
            }
            Map<StaleCallKind, List<ToolCallRecord>> frozen = new EnumMap<>(StaleCallKind.class);
            if (grouped != null) {
                grouped.forEach((kind, records) -> frozen.put(kind, List.copyOf(records)));
            }
            grouped = frozen;
        }

        /**
         * 取某一类别的调用。
         *
         * @param kind 类别
         * @return 调用列表（不可变）
         */
        public List<ToolCallRecord> of(StaleCallKind kind) {
            return grouped.getOrDefault(kind, List.of());
        }

        /**
         * 需要人过问的调用总数（查证 + 人工）。
         *
         * @return 数量
         */
        public int needingAttention() {
            return of(StaleCallKind.NEEDS_PROBE).size() + of(StaleCallKind.NEEDS_HUMAN).size();
        }
    }
}
