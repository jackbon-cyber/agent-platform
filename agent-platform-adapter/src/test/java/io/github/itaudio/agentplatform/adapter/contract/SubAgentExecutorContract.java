package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * 子智能体执行端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：它把「一个子智能体执行实现必须满足什么」
 * 写成一组静态断言方法，由参数化运行器
 * （{@code SubAgentExecutorContractTest}）把各实现逐个喂进来执行。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「派发标识必须唯一」这类断言只有在实现无残留状态时才成立。
 *
 * <p><b>为什么断言写在测试侧而不是生产侧</b>：
 * 契约断言若写在生产代码里，它就成了「实现自己给自己打分」；
 * 放在测试侧，实现无法绕过 —— 实现只有两个选择：通过断言，或者不通过。
 */
public final class SubAgentExecutorContract {

    /** 契约断言使用的子智能体名称。 */
    public static final String SUB_AGENT_NAME = "contract-subagent";

    /** 契约断言使用的指令。 */
    public static final String INSTRUCTION = "请执行契约测试指令";

    /** 契约断言使用的正常超时。 */
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** 契约断言使用的空白子智能体名称。 */
    public static final String BLANK_NAME = "  ";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private SubAgentExecutorContract() {
    }

    /**
     * 执行全部子智能体执行契约断言。
     *
     * @param executorFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<SubAgentExecutorPort> executorFactory) {
        assertThat(executorFactory).as("实现工厂不能为空").isNotNull();
        blankSubAgentNameIsRejected(executorFactory);
        dispatchedResultCarriesTaskId(executorFactory);
        taskIdsAreUniqueAcrossDispatches(executorFactory);
        awaitingResultReturnsAResult(executorFactory);
        cancellingAnUnknownTaskDoesNotThrow(executorFactory);
        blankTaskIdIsRejected(executorFactory);
        degradationStateIsDeclared(executorFactory);
        cancellationCapabilityIsDeclared(executorFactory);
    }

    /**
     * 实现清单中必须同时存在降级实现与非降级实现。
     *
     * @param implementations 实现清单；不可为空
     */
    public static void implementationsMustIncludeBothDegradedAndProduction(
            List<Implementation> implementations) {
        assertThat(implementations)
                .as("实现清单不能为空 —— 否则降级实现的覆盖要求无从校验")
                .isNotEmpty();
        List<Implementation> degraded = implementations.stream()
                .filter(Implementation::declaresDegradation)
                .toList();
        List<Implementation> production = implementations.stream()
                .filter(implementation -> !implementation.declaresDegradation())
                .toList();

        assertThat(degraded)
                .as("实现清单中必须至少有一个降级实现 —— "
                        + "否则依赖不可用时平台将直接失败，降级机制形同虚设")
                .isNotEmpty();
        assertThat(production)
                .as("实现清单中必须至少有一个非降级实现 —— "
                        + "否则降级与非降级无从区分，能力声明失去判别力")
                .isNotEmpty();
    }

    /**
     * 空白子智能体名称必须被拒绝。
     *
     * @param executorFactory 实现工厂
     */
    public static void blankSubAgentNameIsRejected(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();

        assertThatThrownBy(() -> executor.dispatch(
                        new SubAgentExecutionRequest(BLANK_NAME, INSTRUCTION, null, TIMEOUT)))
                .as("空白子智能体名称必须被拒绝 —— 它是派发路由的唯一依据")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> executor.dispatch(null))
                .as("空执行请求必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 派发句柄必须携带任务标识。
     *
     * <p><b>为什么这条不可省略</b>：
     * 调用方要靠任务标识发起取消与追踪 ——
     * 不回传就等于让调用方对已派发任务失去<b>任何</b>控制力。
     *
     * @param executorFactory 实现工厂
     */
    public static void dispatchedResultCarriesTaskId(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();

        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of(SUB_AGENT_NAME, INSTRUCTION, TIMEOUT));

        assertThat(handle)
                .as("派发必须返回任务句柄")
                .isNotNull();
        assertThat(handle.taskId())
                .as("任务句柄必须携带任务标识 —— 否则调用方无法取消与追踪")
                .isNotBlank();
        assertThat(handle.subAgentName())
                .as("任务句柄必须携带子智能体名称 —— 否则失败时无法定位是谁的活")
                .isEqualTo(SUB_AGENT_NAME);
    }

    /**
     * 等待结果必须返回带任务标识的结果。
     *
     * <p><b>为什么派发与等待要分成两步</b>：
     * 若派发是同步的（派发即等结果），
     * 调用方就<b>永远拿不到任务标识</b> ——
     * 那时「取消」只能作用于一个早已完成的任务，形同虚设。
     *
     * @param executorFactory 实现工厂
     */
    public static void awaitingResultReturnsAResult(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();
        SubAgentTaskHandle handle = executor.dispatch(
                SubAgentExecutionRequest.of(SUB_AGENT_NAME, INSTRUCTION, TIMEOUT));

        SubAgentExecutionResult result = executor.awaitResult(handle.taskId(), TIMEOUT);

        assertThat(result)
                .as("等待结果必须返回执行结果")
                .isNotNull();
        assertThat(result.taskId())
                .as("执行结果必须回传任务标识")
                .isEqualTo(handle.taskId());
    }

    /**
     * 不同派发的任务标识必须互不相同。
     *
     * <p><b>为什么这条不可省略</b>：
     * 任务标识撞号会让「取消 A」误取消 B ——
     * 那是一个<b>静默的、指向错误任务</b>的破坏。
     *
     * @param executorFactory 实现工厂
     */
    public static void taskIdsAreUniqueAcrossDispatches(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();

        String firstTaskId = executor.dispatch(
                SubAgentExecutionRequest.of(SUB_AGENT_NAME, INSTRUCTION, TIMEOUT)).taskId();
        String secondTaskId = executor.dispatch(
                SubAgentExecutionRequest.of(SUB_AGENT_NAME, INSTRUCTION, TIMEOUT)).taskId();

        assertThat(firstTaskId)
                .as("不同派发的任务标识必须互不相同 —— 撞号会让取消误伤其他任务")
                .isNotEqualTo(secondTaskId);
    }

    /**
     * 取消不存在的任务不得抛异常。
     *
     * <p><b>为什么这条不可省略</b>：
     * 取消与派发之间存在天然竞态（任务可能已经结束），
     * 那种情况下「取消」应被视为<b>已经达成目标</b>而非失败。
     * 若它抛异常，调用方的取消逻辑就得包一层 try-catch，
     * 于是「任务已经结束了」这个常见状态变成了一个必须处理的异常。
     *
     * @param executorFactory 实现工厂
     */
    public static void cancellingAnUnknownTaskDoesNotThrow(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();

        assertThat(executor.cancel("不存在的任务标识"))
                .as("取消不存在的任务不得抛异常 —— 竞态下「已结束」等于「已达成目标」")
                .isNotNull();
    }

    /**
     * 空白任务标识必须被拒绝。
     *
     * @param executorFactory 实现工厂
     */
    public static void blankTaskIdIsRejected(Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();

        assertThatThrownBy(() -> executor.cancel(BLANK_NAME))
                .as("空白任务标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 降级标记必须被声明。
     *
     * @param executorFactory 实现工厂
     */
    public static void degradationStateIsDeclared(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();
        String degraded = executor.capability().attribute(SubAgentExecutorPort.DEGRADED).orElse(null);

        assertThat(degraded)
                .as("降级标记必须被声明 —— 否则降级事实无法与实现类名脱钩")
                .isNotNull();
        assertThat(degraded)
                .as("降级标记的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 取消能力必须被声明。
     *
     * @param executorFactory 实现工厂
     */
    public static void cancellationCapabilityIsDeclared(
            Supplier<SubAgentExecutorPort> executorFactory) {
        SubAgentExecutorPort executor = executorFactory.get();
        String supportsCancellation = executor.capability()
                .attribute(SubAgentExecutorPort.SUPPORTS_CANCELLATION)
                .orElse(null);

        assertThat(supportsCancellation)
                .as("取消能力必须被声明 —— 谎称支持会让调用方以为长任务已经停下")
                .isNotNull();
        assertThat(supportsCancellation)
                .as("取消能力的取值必须是 true 或 false")
                .isIn("true", "false");
    }

    /**
     * 一条实现清单条目 —— 实现名称与产出干净实例的工厂。
     *
     * @param name            实现名称；用于断言失败时定位
     * @param executorFactory 产出干净实现实例的工厂
     */
    public record Implementation(String name, Supplier<SubAgentExecutorPort> executorFactory) {

        /**
         * 读取本实现的降级标记。
         *
         * @return 降级标记取值；未声明时返回 {@code null}
         */
        public String degradationFlag() {
            return executorFactory.get().capability()
                    .attribute(SubAgentExecutorPort.DEGRADED)
                    .orElse(null);
        }

        /**
         * 判断本实现是否声明自己是降级实现。
         *
         * @return 声明为降级实现返回 {@code true}
         */
        public boolean declaresDegradation() {
            return Boolean.parseBoolean(degradationFlag());
        }
    }
}
