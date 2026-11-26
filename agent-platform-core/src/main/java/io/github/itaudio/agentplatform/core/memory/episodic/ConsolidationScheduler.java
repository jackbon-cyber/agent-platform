package io.github.itaudio.agentplatform.core.memory.episodic;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * 情景记忆<b>定期归并</b>的调度器（tasks.md 5.3）。
 *
 * <p><b>为什么归并需要「定期」触发</b>：归并策略（{@link ConsolidationService}）
 * 只回答「什么算相近重复、合并后长什么样」，它<b>不回答</b>「什么时候做」。
 * 若没有调度，归并就退化为「有人手工调用一次才发生一次」——
 * 契约里写的「叠加时间衰减与<b>定期</b>归并」就只剩「时间衰减」兑现了。
 * 本类补上这半个语义。
 *
 * <p><b>为什么放在 core 而不是 runtime / starter</b>：
 * 归并的<b>节奏</b>是平台语义 —— 它与「合并后信息不丢」「按 Jaccard 相似度分组」
 * 一样，是平台对情景记忆的定义的一部分，而不是宿主的部署选择。
 * 放进宿主层会引入两处耦合：core 的归并语义与宿主的调度配置分家，
 * 以及「装配即开线程」这类生命周期耦合。
 *
 * <p><b>为什么只用 JDK 的 {@link ScheduledExecutorService}</b>：
 * core <b>不得引入 Spring 依赖</b>（core 只依赖 core + adapter，
 * 字节码还须零 {@code io/agentscope}）。用 JDK 调度器，
 * core 保持零框架依赖，宿主想换成 Spring 的 {@code @Scheduled} 也只需替换实现。
 *
 * <p><b>默认不开启</b>：隐式后台任务会在测试与生产里制造不确定性 ——
 * 装配即产生线程、测试之间互相干扰、进程退出时线程是否回收成谜。
 * 因此调度器<b>必须被显式启用</b>（见 {@link #start()}）才产生后台线程。
 *
 * <p><b>失败不挂调度线程</b>：一次归并抛异常只记录并跳过本周期，
 * 调度线程继续跑下一个周期 —— 一次数据层的偶发故障不应让归并永久停摆。
 *
 * <p><b>生命周期</b>：本类实现 {@link AutoCloseable}，
 * {@link #close()} 关闭线程池并等待其在途任务结束 ——
 * 装配/容器关闭时调度随之终止，不泄漏线程。
 */
public final class ConsolidationScheduler implements AutoCloseable {

    /** 调度线程名的前缀。 */
    static final String THREAD_NAME_PREFIX = "agent-platform-consolidation-";

    /** 默认归并周期（分钟）。 */
    public static final long DEFAULT_INTERVAL_MINUTES = 60L;

    /** 归并动作的审计标识 —— 一次归并周期对应一条记录。 */
    public static final String AUDIT_ACTION = "memory.episodic.consolidation";

    /** 归并失败时的审计标识。 */
    public static final String AUDIT_FAILURE_ACTION = "memory.episodic.consolidation.failed";

    /** 归并动作 —— 被周期性调用的业务动作。 */
    private final Runnable consolidationAction;

    /** 审计出口 —— 记录归并周期与失败（动作标识 + 明细）。 */
    private final BiConsumer<String, String> audit;

    /** 归并周期。 */
    private final Duration interval;

    /** 调度线程池；{@code null} 表示尚未启动 —— 启动前不产生任何线程。 */
    private volatile ScheduledExecutorService executor;

    /** 在途的调度任务；用于 {@link #close()} 时取消。 */
    private volatile ScheduledFuture<?> scheduledFuture;

    /** 是否已启动。 */
    private final AtomicBoolean started = new AtomicBoolean(false);

    /** 是否已关闭。 */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /** 已完成的归并周期数 —— 供测试与运行期观测。 */
    private final AtomicLong completedCycles = new AtomicLong(0L);

    /**
     * 以默认周期创建调度器。
     *
     * @param consolidationAction 归并动作；不可为 {@code null}
     * @param audit               审计出口；不可为 {@code null}
     */
    public ConsolidationScheduler(Runnable consolidationAction, BiConsumer<String, String> audit) {
        this(consolidationAction, audit, Duration.ofMinutes(DEFAULT_INTERVAL_MINUTES));
    }

    /**
     * 创建调度器。
     *
     * @param consolidationAction 归并动作；不可为 {@code null}
     * @param audit               审计出口；不可为 {@code null}
     * @param interval            归并周期；必须为正数
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ConsolidationScheduler(
            Runnable consolidationAction, BiConsumer<String, String> audit, Duration interval) {
        if (consolidationAction == null) {
            throw new IllegalArgumentException("归并动作不能为空");
        }
        if (audit == null) {
            throw new IllegalArgumentException("审计出口不能为空");
        }
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("归并周期必须为正数");
        }
        this.consolidationAction = consolidationAction;
        this.audit = audit;
        this.interval = interval;
    }

    /**
     * 启动周期调度。
     *
     * <p><b>幂等</b>：重复调用不产生第二个线程池，也不重复调度。
     *
     * @return 本调度器
     * @throws IllegalStateException 调度器已关闭时抛出
     */
    public ConsolidationScheduler start() {
        if (closed.get()) {
            throw new IllegalStateException("归并调度器已关闭，不可再启动");
        }
        if (!started.compareAndSet(false, true)) {
            return this;
        }
        ScheduledExecutorService created = Executors.newSingleThreadScheduledExecutor(threadFactory());
        this.executor = created;
        this.scheduledFuture = created.scheduleAtFixedRate(
                this::runCycleSafely,
                interval.toMillis(),
                interval.toMillis(),
                TimeUnit.MILLISECONDS);
        return this;
    }

    /**
     * 关闭调度器 —— 停止后台线程并等待在途任务结束。
     *
     * <p><b>幂等</b>：重复调用无副作用。
     *
     * <p><b>关闭后 {@link #started()} 返回 {@code false}</b>：
     * 「已启动」说的是「当前正在调度」，
     * 线程池已关停时若仍报「已启动」，观测者会误判后台任务还活着。
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        ScheduledFuture<?> future = this.scheduledFuture;
        if (future != null) {
            future.cancel(false);
        }
        ScheduledExecutorService current = this.executor;
        if (current != null) {
            current.shutdown();
            try {
                // 等待在途归并结束 —— 但不无限期等待：归并卡住不该拖住容器关闭。
                if (!current.awaitTermination(SHUTDOWN_AWAIT_SECONDS, TimeUnit.SECONDS)) {
                    current.shutdownNow();
                }
            } catch (InterruptedException exception) {
                current.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        // 线程池已关停 —— 「已启动」不再成立。
        started.set(false);
    }

    /**
     * 返回归并周期。
     *
     * @return 归并周期
     */
    public Duration interval() {
        return interval;
    }

    /**
     * 返回本调度器是否已启动。
     *
     * @return 已启动返回 {@code true}
     */
    public boolean started() {
        return started.get();
    }

    /**
     * 返回已完成的归并周期数。
     *
     * @return 已完成的周期数
     */
    public long completedCycles() {
        return completedCycles.get();
    }

    /**
     * 执行一个归并周期。
     *
     * <p><b>失败不外泄</b>：异常被捕获并记入审计，调度线程继续跑下一个周期。
     *
     * @throws IllegalStateException 调度器已关闭时抛出（周期开始时检查）
     */
    void runCycle() {
        if (closed.get()) {
            throw new IllegalStateException("归并调度器已关闭，不可再执行周期");
        }
        consolidationAction.run();
        completedCycles.incrementAndGet();
    }

    /**
     * 执行一个归并周期并吞掉异常 —— 供调度线程使用。
     *
     * <p><b>为什么必须吞掉</b>：{@code scheduleAtFixedRate} 的任务一旦抛出未捕获异常，
     * 后续周期<b>全部不再执行</b> —— 一次偶发故障就让归并永久停摆，
     * 且没有任何外部信号表明它停了。
     *
     * <p><b>成功与失败必须用不同的动作标识</b>：失败若混在成功动作的明细里，
     * 运维无法区分两者 —— 「失败也要留痕」形同虚设。
     * 因此审计出口接收 <b>(动作标识, 明细)</b>，
     * 成功记 {@link #AUDIT_ACTION}，失败记 {@link #AUDIT_FAILURE_ACTION}。
     */
    private void runCycleSafely() {
        try {
            runCycle();
            audit.accept(AUDIT_ACTION, "");
        } catch (RuntimeException failure) {
            // 记入审计后继续 —— 下个周期照常执行。
            audit.accept(AUDIT_FAILURE_ACTION, String.valueOf(failure.getMessage()));
        }
    }

    /**
     * 创建调度线程工厂。
     *
     * <p><b>守护线程</b>：即便调用方忘了 {@link #close()}，
     * 线程也不会阻止 JVM 退出 —— 后台任务不应拖住进程生命周期。
     *
     * @return 线程工厂
     */
    private static ThreadFactory threadFactory() {
        AtomicLong counter = new AtomicLong(0L);
        return runnable -> {
            Thread thread = new Thread(runnable, THREAD_NAME_PREFIX + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** 关闭时等待在途任务结束的最长秒数。 */
    private static final long SHUTDOWN_AWAIT_SECONDS = 5L;
}
