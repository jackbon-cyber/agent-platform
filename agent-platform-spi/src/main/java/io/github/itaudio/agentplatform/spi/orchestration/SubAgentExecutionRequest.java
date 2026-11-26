package io.github.itaudio.agentplatform.spi.orchestration;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 子智能体执行请求 —— 「派发什么、给多少时间、带什么上下文」。
 *
 * <p><b>为什么请求里带「超时」而不是由实现决定</b>：
 * 超时是<b>调用方的业务约束</b>（这次交互最多等多久），
 * 不是实现的实现细节 ——
 * 实现自己定超时，同一段代码在不同实现下的响应特性就不同，
 * 上层的 SLA 就无从保证。
 *
 * <p><b>为什么上下文是映射而不是框架类型</b>：
 * 上下文承载的是「本次子任务要看到的附加信息」，
 * 框架类型会让契约绑死在一个框架上。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param subAgentName 子智能体名称；不可为空白
 * @param instruction  给子智能体的指令；不可为空白
 * @param context      附加上下文；缺省时视为空映射
 * @param timeout      执行超时；不可为 {@code null} 且必须为正
 */
public record SubAgentExecutionRequest(
        String subAgentName,
        String instruction,
        Map<String, Object> context,
        Duration timeout) {

    /**
     * 规范化构造：校验必填字段并冻结上下文映射。
     *
     * @throws IllegalArgumentException 子智能体名称或指令为空白、
     *         超时为 {@code null} 或非正时抛出
     */
    public SubAgentExecutionRequest {
        if (subAgentName == null || subAgentName.isBlank()) {
            throw new IllegalArgumentException("子智能体名称不能为空");
        }
        if (instruction == null || instruction.isBlank()) {
            throw new IllegalArgumentException("子智能体指令不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("子智能体执行超时不能为空");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("子智能体执行超时必须为正数: " + timeout);
        }
        subAgentName = subAgentName.trim();
        instruction = instruction.trim();
        if (context != null) {
            for (Map.Entry<String, Object> entry : context.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("上下文键名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("上下文取值不能为空: " + entry.getKey());
                }
            }
        }
        context = context == null ? Map.of() : Map.copyOf(context);
    }

    /**
     * 构造一个不带附加上下文的请求。
     *
     * @param subAgentName 子智能体名称
     * @param instruction  子智能体指令
     * @param timeout      执行超时
     * @return 执行请求
     */
    public static SubAgentExecutionRequest of(
            String subAgentName, String instruction, Duration timeout) {
        return new SubAgentExecutionRequest(subAgentName, instruction, Map.of(), timeout);
    }
}
