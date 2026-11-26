package io.github.itaudio.agentplatform.spi.orchestration;

import java.time.Duration;
import java.util.Map;

/**
 * 技能执行请求 —— 「执行哪个技能、带什么参数、给多少时间」。
 *
 * <p><b>为什么请求里带「超时」而不是由实现决定</b>：
 * 超时是<b>调用方的业务约束</b>（这次交互最多等多久），
 * 不是实现的实现细节 —— 实现自己定超时，
 * 同一段代码在不同实现下的响应特性就不同，上层的 SLA 就无从保证。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param skillCompositeId 技能复合标识；不可为空白
 * @param arguments        调用参数；缺省时视为空映射
 * @param timeout          执行超时；不可为 {@code null} 且必须为正
 */
public record SkillExecutionRequest(
        String skillCompositeId,
        Map<String, Object> arguments,
        Duration timeout) {

    /**
     * 规范化构造：校验必填字段并冻结参数映射。
     *
     * @throws IllegalArgumentException 技能标识为空白、超时为 {@code null}
     *         或非正、参数映射含空键空值时抛出
     */
    public SkillExecutionRequest {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能复合标识不能为空");
        }
        if (timeout == null) {
            throw new IllegalArgumentException("技能执行超时不能为空");
        }
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("技能执行超时必须为正数: " + timeout);
        }
        if (arguments != null) {
            for (Map.Entry<String, Object> entry : arguments.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("技能参数键名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("技能参数取值不能为空: " + entry.getKey());
                }
            }
        }
        skillCompositeId = skillCompositeId.trim();
        arguments = arguments == null ? Map.of() : Map.copyOf(arguments);
    }

    /**
     * 构造一个不带参数的执行请求。
     *
     * @param skillCompositeId 技能复合标识
     * @param timeout          执行超时
     * @return 执行请求
     */
    public static SkillExecutionRequest of(String skillCompositeId, Duration timeout) {
        return new SkillExecutionRequest(skillCompositeId, Map.of(), timeout);
    }
}
