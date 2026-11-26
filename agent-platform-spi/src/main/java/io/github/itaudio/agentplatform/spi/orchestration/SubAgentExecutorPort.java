package io.github.itaudio.agentplatform.spi.orchestration;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Duration;

/**
 * 子智能体执行端口 —— 第 5 层的可插拔边界。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何框架类型（子智能体运行时对象、远程委派 SDK 类型）。
 * 「框架内子智能体」与「远程委派」两种执行形态的差异，
 * 全部收敛在实现内部 —— 契约只表达「派发一个子任务并收回结果」。
 *
 * <p><b>「执行」与「声明」是分离的</b>：
 * {@link io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration}
 * 表达的是<b>装配期</b>的静态声明（有哪些子智能体、权限如何收紧），
 * 本端口表达的是<b>运行期</b>的动作（派发、回收、超时、取消）。
 * 两者混在一起，装配期的声明就会背上运行期的执行负担，
 * 于是「声明一个子智能体」变成「实现一整套运行时」。
 *
 * <p><b>为什么「派发」与「结果回收」是两步</b>：
 * 若派发是同步的（派发即等结果），
 * 调用方就<b>永远拿不到任务标识</b> ——
 * 因为标识只有在派发返回时才产生，而那时任务早已结束。
 * 于是「取消」这个能力在同步模型下<b>形同虚设</b>：
 * 调用方唯一能取消的，是一个早已完成的任务。
 * 两步式让调用方先拿到标识、再决定等多久、要不要取消。
 *
 * <p><b>取消必须真的能取消</b>：{@link #cancel(String)} 不得只是记个标记 ——
 * 子智能体往往在跑长任务，不取消就等于<b>资源泄漏</b>。
 * 契约要求实现对已派发任务提供可验证的终止手段。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface SubAgentExecutorPort extends CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "orchestration.subagent";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 能力维度键名 —— 声明本实现是否支持取消。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 不支持取消的实现必须如实声明 {@code "false"} ——
     * 谎称支持会让调用方以为长任务已经停下。
     */
    String SUPPORTS_CANCELLATION = "supportsCancellation";

    /**
     * 能力维度键名 —— 声明本实现是否支持跨进程委派。
     *
     * <p>取值约定为字符串 {@code "true"} / {@code "false"}。
     * 同进程执行声明 {@code "false"}，远程委派声明 {@code "true"}。
     */
    String SUPPORTS_REMOTE_DELEGATION = "supportsRemoteDelegation";

    /**
     * 返回本实现的标识。
     *
     * <p><b>用途是部署配置与可诊断性</b>，不是能力标识。
     *
     * @return 实现标识；不可为空白
     */
    String id();

    /**
     * 派发一个子任务给子智能体，<b>立即返回</b>任务句柄。
     *
     * <p><b>为什么必须立即返回</b>：
     * 返回的 {@link SubAgentTaskHandle#taskId()} 是后续
     * {@link #awaitResult(String, Duration)} 与 {@link #cancel(String)} 的入口 ——
     * 若派发要等结果才返回，调用方就<b>没有任何途径</b>在任务运行期间取消它。
     *
     * <p><b>派发标识的语义</b>：实现必须为每次派发生成一个<b>唯一</b>的任务标识。
     * 调用方<b>不需要</b>自己生成 ——
     * 让调用方生成会诱使它用可预测的标识（如自增序号），
     * 那在并发派发下会撞号。
     *
     * @param request 子任务请求；不可为 {@code null}
     * @return 任务句柄；不可为 {@code null}
     * @throws IllegalArgumentException 请求为 {@code null} 时抛出
     * @throws SubAgentExecutionException 派发失败时抛出（错误须可定位）
     */
    SubAgentTaskHandle dispatch(SubAgentExecutionRequest request);

    /**
     * 等待一个已派发任务的执行结果。
     *
     * <p><b>超时必须真的超时</b>：超过给定时长后实现 SHALL 返回
     * 一个「已超时」的结果并终止任务，不得让调用方无限期等待。
     *
     * @param taskId  任务标识；不可为空白
     * @param timeout 等待时长；不可为 {@code null} 且必须为正
     * @return 执行结果；不可为 {@code null}
     * @throws IllegalArgumentException 任务标识为空白或超时非法时抛出
     * @throws SubAgentExecutionException 任务执行失败时抛出（错误须可定位）
     */
    SubAgentExecutionResult awaitResult(String taskId, Duration timeout);

    /**
     * 取消一次已派发的子任务。
     *
     * <p><b>取消不存在的任务不得抛异常</b>：
     * 取消与派发之间存在天然竞态（任务可能已经结束），
     * 那种情况下「取消」应被视为<b>已经达成目标</b>而非失败。
     *
     * @param taskId 派发返回的任务标识；不可为空白
     * @return 取消成功（或任务已结束）返回 {@code true}
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    boolean cancel(String taskId);

    /**
     * 返回本实现声明的能力维度。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();

    /**
     * 子智能体执行端口的失败异常。
     *
     * <p>本异常类型只携带<b>字符串</b>信息，零技术栈类型。
     */
    class SubAgentExecutionException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明任务与原因）
         */
        public SubAgentExecutionException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public SubAgentExecutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
