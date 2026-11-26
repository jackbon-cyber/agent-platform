package io.github.itaudio.agentplatform.adapter.orchestration.subagent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 同进程子智能体执行器的实现专属测试 —— 覆盖契约套件管不到的语义。
 *
 * <p><b>为什么这些断言不在契约套件里</b>：
 * 「超时真的中断了执行线程」「取消真的停下了任务」
 * 是<b>这一种实现</b>的执行机制，
 * 不是所有实现都必须以同样方式做到的 ——
 * 契约只约束「超时后必须返回超时结果」这个<b>可观察</b>行为。
 */
class InProcessSubAgentExecutorTest {

    /** 测试使用的超时。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /**
     * 产出一条执行逻辑 —— 直接返回固定输出。
     *
     * @param output 输出文本
     * @return 执行逻辑
     */
    private static InProcessSubAgentExecutor.SubAgentLogic echoLogic(String output) {
        return request -> output;
    }

    /**
     * 产出一条会一直睡下去的执行逻辑 —— 收到中断时记下并退出。
     *
     * @param started   启动信号
     * @param interrupted 中断信号
     * @return 执行逻辑
     */
    private static InProcessSubAgentExecutor.SubAgentLogic blockingLogic(
            CountDownLatch started, CountDownLatch interrupted) {
        return request -> {
            started.countDown();
            try {
                Thread.sleep(TimeUnit.MINUTES.toMillis(5));
            } catch (InterruptedException interruptedSignal) {
                interrupted.countDown();
                Thread.currentThread().interrupt();
                return "被中断";
            }
            return "不该走到这里";
        };
    }

    @Test
    @DisplayName("执行结果带回子智能体的输出")
    void resultCarriesTheOutput() {
        InProcessSubAgentExecutor executor =
                new InProcessSubAgentExecutor(echoLogic("执行完成"));

        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of("worker", "干活", TIMEOUT));
        SubAgentExecutionResult result = executor.awaitResult(handle.taskId(), TIMEOUT);

        assertThat(result.output()).isEqualTo("执行完成");
        assertThat(result.timedOut()).isFalse();
        executor.close();
    }

    @Test
    @DisplayName("超过超时时间时返回超时结果，且执行线程被中断")
    void exceedingTimeoutYieldsTimedOutResultAndInterruptsExecution() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        InProcessSubAgentExecutor executor =
                new InProcessSubAgentExecutor(blockingLogic(started, interrupted));

        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of("worker", "长任务", TIMEOUT));
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

        SubAgentExecutionResult result = executor.awaitResult(
                handle.taskId(), Duration.ofMillis(200));

        assertThat(result.timedOut())
                .as("超过超时时间必须返回超时结果")
                .isTrue();
        assertThat(interrupted.await(2, TimeUnit.SECONDS))
                .as("超时必须真的中断执行线程 —— 只返回超时结果而让任务继续跑等于资源泄漏")
                .isTrue();
        executor.close();
    }

    @Test
    @DisplayName("取消已派发的任务会停掉它")
    void cancellingARunningTaskStopsIt() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        InProcessSubAgentExecutor executor =
                new InProcessSubAgentExecutor(blockingLogic(started, interrupted));

        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of("worker", "长任务", TIMEOUT));
        assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();

        boolean cancelled = executor.cancel(handle.taskId());

        assertThat(cancelled)
                .as("取消一个正在运行的任务必须返回取消成功")
                .isTrue();
        assertThat(interrupted.await(2, TimeUnit.SECONDS))
                .as("取消必须真的中断执行线程 —— 否则长任务会一直跑下去")
                .isTrue();
        executor.close();
    }

    @Test
    @DisplayName("执行失败时抛出可定位的异常")
    void executionFailureYieldsLocatableException() {
        SubAgentExecutorPort executor = new InProcessSubAgentExecutor(request -> {
            throw new IllegalStateException("子任务内部故障");
        });

        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of("worker", "干活", TIMEOUT));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> executor.awaitResult(handle.taskId(), TIMEOUT))
                .as("执行失败必须抛出契约自有的异常类型")
                .isInstanceOf(SubAgentExecutorPort.SubAgentExecutionException.class)
                .hasMessageContaining("worker")
                .hasMessageContaining("子任务内部故障");
    }
}
