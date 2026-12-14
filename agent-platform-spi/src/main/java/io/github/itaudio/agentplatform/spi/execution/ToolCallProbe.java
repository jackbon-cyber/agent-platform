package io.github.itaudio.agentplatform.spi.execution;

/**
 * 对结果未知调用的查证入口。
 *
 * <p><b>为什么要有它</b>：调用超时后，唯一安全的下一步是「去问外部系统到底发生没有」。
 * 没有查证能力时，重放就是赌博 —— 而赌注是重复扣费。
 *
 * <p><b>实现方必须遵守</b>：
 * <ul>
 *   <li>查不到就返回 {@link ToolCallResolution#UNVERIFIABLE}，<b>不得</b>猜一个结果；</li>
 *   <li>不得有副作用 —— 查证本身必须是只读的。</li>
 * </ul>
 */
@FunctionalInterface
public interface ToolCallProbe {

    /**
     * 查证一次调用的结果。
     *
     * @param record 结果未知的调用流水
     * @return 查证结论
     */
    ToolCallResolution probe(ToolCallRecord record);
}
