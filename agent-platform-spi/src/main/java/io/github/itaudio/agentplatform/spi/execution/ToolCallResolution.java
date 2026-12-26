package io.github.itaudio.agentplatform.spi.execution;

/**
 * 对结果未知调用的查证结论。
 *
 * <p><b>为什么是三态而不是布尔</b>：
 * 布尔只能表达「发生了 / 没发生」，而现实里最常见的是第三种 ——「查不到」。
 * 把它硬塞进布尔，调用方只能猜；而猜错的代价不对称：
 * 猜「没发生」而实际发生了，就是重复副作用。
 *
 * <p>三态各自对应一个唯一安全的动作：
 * <ul>
 *   <li>{@link #CONFIRMED_EXECUTED} → 记为成功，<b>不再重放</b>；</li>
 *   <li>{@link #CONFIRMED_NOT_EXECUTED} → 可以发起新尝试；</li>
 *   <li>{@link #UNVERIFIABLE} → <b>转人工</b>，在人工决定前不得重放。</li>
 * </ul>
 */
public enum ToolCallResolution {

    /** 查证确认外部动作已发生。 */
    CONFIRMED_EXECUTED,

    /** 查证确认外部动作未发生。 */
    CONFIRMED_NOT_EXECUTED,

    /** 无法查证 —— 外部系统不提供查询能力或结果不确定。 */
    UNVERIFIABLE;

    /**
     * 该结论下是否允许发起新的尝试。
     *
     * @return 仅 {@link #CONFIRMED_NOT_EXECUTED} 返回 {@code true}
     */
    public boolean allowsNewAttempt() {
        return this == CONFIRMED_NOT_EXECUTED;
    }

    /**
     * 该结论下是否必须先由人工决定。
     *
     * @return 仅 {@link #UNVERIFIABLE} 返回 {@code true}
     */
    public boolean requiresHumanDecision() {
        return this == UNVERIFIABLE;
    }
}
