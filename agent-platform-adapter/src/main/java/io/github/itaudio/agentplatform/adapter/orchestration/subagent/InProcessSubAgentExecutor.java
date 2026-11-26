package io.github.itaudio.agentplatform.adapter.orchestration.subagent;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 同进程子智能体执行器 —— 第 5 层的<b>生产实现</b>。
 *
 * <p><b>它不是「测试替身」</b>：同进程执行是真实的执行形态
 * （单机部署、资源受限场景、远程委派不可用时的兜底路径），
 * 它与「远程委派」是同一端口下的两种实现，而不是「真/假」之分。
 *
 * <p><b>执行由调用方提供的执行逻辑完成</b>：
 * 本类负责的是<b>编排语义</b>（派发标识、超时、取消、结果归一），
 * 具体的「子智能体怎么跑」由注入的 {@link SubAgentLogic} 决定 ——
 * 于是「同进程执行」这个端口形态可以被任何执行策略复用，
 * 而不必把某种框架写死在本类里。
 *
 * <p><b>派发立即返回</b>：
 * {@link #dispatch} 把任务提交到线程池后<b>立刻</b>返回任务句柄，
 * 调用方据此可以在任务运行期间取消它 ——
 * 若派发要等结果才返回，取消能力就无处落地。
 *
 * <p><b>超时是真的超时</b>：
 * 等待方按指定的超时时间等待；超时后实现<b>中断</b>执行线程
 * 并返回超时结果 —— 只「返回超时结果」而让任务继续跑，等于资源泄漏。
 *
 * <p><b>取消是真的取消</b>：
 * 取消会中断对应的执行线程 ——
 * 任务结束后回看结果时能知道它是被取消的。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InProcessSubAgentExecutor implements SubAgentExecutorPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.ORCHESTRATION_SUBAGENT_IN_PROCESS;

    /** 端口标识。 */
    public static final String PORT_ID = SubAgentExecutorPort.PORT_ID;

    /** 执行线程池的核心线程数。 */
    public static final int CORE_POOL_SIZE = 4;

    /** 执行线程池的最大线程数。 */
    public static final int MAXIMUM_POOL_SIZE = 16;

    /** 执行线程池的等待队列容量 —— 有界，避免派发堆积吃满内存。 */
    public static final int QUEUE_CAPACITY = 64;

    /** 派发标识序号 —— 保证同进程内派发标识唯一。 */
    private final AtomicLong taskSequence = new AtomicLong();

    /** 执行逻辑。 */
    private final SubAgentLogic logic;

    /** 已派发任务的执行句柄 —— 键为派发标识，用于取消与取结果。 */
    private final Map<String, FutureTask<String>> runningTasks = new ConcurrentHashMap<>();

    /** 已派发任务的子智能体名称 —— 键为派发标识，用于让失败消息可定位。 */
    private final Map<String, String> subAgentNames = new ConcurrentHashMap<>();

    /** 执行线程池。 */
    private final ThreadPoolExecutor executor;

    /**
     * 以执行逻辑创建。
     *
     * @param logic 执行逻辑；不可为 {@code null}
     * @throws IllegalArgumentException 执行逻辑为 {@code null} 时抛出
     */
    public InProcessSubAgentExecutor(SubAgentLogic logic) {
        if (logic == null) {
            throw new IllegalArgumentException("子智能体执行逻辑不能为空");
        }
        this.logic = logic;
        this.executor = new ThreadPoolExecutor(
                CORE_POOL_SIZE,
                MAXIMUM_POOL_SIZE,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                new SubAgentThreadFactory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public SubAgentTaskHandle dispatch(SubAgentExecutionRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("子智能体执行请求不能为空");
        }
        String taskId = "subagent-task-" + taskSequence.incrementAndGet();
        FutureTask<String> task = new FutureTask<>(() -> logic.execute(request));
        runningTasks.put(taskId, task);
        subAgentNames.put(taskId, request.subAgentName());
        try {
            executor.execute(task);
        } catch (RejectedExecutionException rejected) {
            runningTasks.remove(taskId);
            subAgentNames.remove(taskId);
            throw new SubAgentExecutorPort.SubAgentExecutionException(
                    "子智能体 " + request.subAgentName() + " 的任务 " + taskId + " 未能派发: "
                            + rejected.getMessage(),
                    rejected);
        }
        return new SubAgentTaskHandle(taskId, request.subAgentName());
    }

    @Override
    public SubAgentExecutionResult awaitResult(String taskId, Duration timeout) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体任务标识不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("子智能体结果等待超时不能为空");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("子智能体结果等待超时必须为正数: " + timeout);
        }
        FutureTask<String> task = runningTasks.get(taskId.trim());
        if (task == null) {
            throw new SubAgentExecutorPort.SubAgentExecutionException(
                    "子智能体任务 " + taskId + " 不存在 —— 可能从未派发或已被回收");
        }
        try {
            String output = task.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            return SubAgentExecutionResult.completed(taskId.trim(), output);
        } catch (TimeoutException expired) {
            // 超时 —— 中断执行线程，让它真的停下来。
            task.cancel(true);
            runningTasks.remove(taskId.trim());
            subAgentNames.remove(taskId.trim());
            return SubAgentExecutionResult.timedOut(taskId.trim());
        } catch (InterruptedException interrupted) {
            // 当前等待线程被中断 —— 恢复中断标记并把任务停掉。
            Thread.currentThread().interrupt();
            task.cancel(true);
            throw new SubAgentExecutorPort.SubAgentExecutionException(
                    "等待子智能体任务 " + taskId + " 的结果时被中断",
                    interrupted);
        } catch (ExecutionException failure) {
            runningTasks.remove(taskId.trim());
            String subAgentName = subAgentNames.remove(taskId.trim());
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            throw new SubAgentExecutorPort.SubAgentExecutionException(
                    "子智能体 " + subAgentName + " 的任务 " + taskId + " 执行失败: "
                            + cause.getMessage(),
                    cause);
        } catch (java.util.concurrent.CancellationException cancelled) {
            runningTasks.remove(taskId.trim());
            subAgentNames.remove(taskId.trim());
            throw new SubAgentExecutorPort.SubAgentExecutionException(
                    "子智能体任务 " + taskId + " 已被取消，无法回收结果",
                    cancelled);
        }
    }

    @Override
    public boolean cancel(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体任务标识不能为空");
        }
        FutureTask<String> task = runningTasks.get(taskId.trim());
        if (task == null) {
            // 任务不存在（尚未派发或已结束）——
            // 取消与派发之间存在天然竞态，那种情况应被视为「已经达成目标」而非失败。
            return false;
        }
        return task.cancel(true);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "false",
                SUPPORTS_CANCELLATION, "true",
                SUPPORTS_REMOTE_DELEGATION, "false"));
    }

    /**
     * 关闭执行器 —— 释放线程池。
     *
     * <p><b>为什么必须有</b>：执行器持有线程池，
     * 不关闭会让进程退出时仍有非守护线程存活。
     */
    public void close() {
        executor.shutdownNow();
    }

    /**
     * 子智能体执行逻辑 —— 「这个子智能体具体怎么跑」。
     *
     * <p><b>为什么把它抽成接口而不是写死在执行器里</b>：
     * 执行器负责的是<b>编排语义</b>（派发标识、超时、取消、结果归一），
     * 这些与「子智能体怎么跑」是两件事 ——
     * 混在一起，每换一种执行策略就要复制整个执行器。
     */
    @FunctionalInterface
    public interface SubAgentLogic {

        /**
         * 执行一次子任务。
         *
         * <p>实现应当<b>响应中断</b> ——
         * 超时与取消都会中断执行线程，
         * 不响应中断的执行逻辑会让取消名存实亡。
         *
         * @param request 执行请求
         * @return 子智能体输出文本
         * @throws RuntimeException 执行失败时抛出
         */
        String execute(SubAgentExecutionRequest request);
    }

    /**
     * 子智能体执行线程工厂 —— 给线程起可诊断的名字。
     */
    private static final class SubAgentThreadFactory implements ThreadFactory {

        /** 线程序号。 */
        private final AtomicInteger threadSequence = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(
                    runnable, "subagent-exec-" + threadSequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
