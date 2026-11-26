package io.github.itaudio.agentplatform.spi.capability;

/**
 * 子智能体调用留痕出口 —— 父智能体派发子任务时记录一条留痕。
 *
 * <p><b>为什么需要它</b>：子智能体的实际派发由框架的子智能体中间件完成，
 * 平台侧看不到框架对象 —— 但治理面要求「子任务失败可定位到具体子智能体」。
 * 本接口是那条路径上的<b>平台契约</b>：框架侧的事件在 adapter 内被翻译成
 * 「哪个运行派了哪个子智能体」这一事实，经本出口进入平台的会话事件流。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与平台契约类型 ——
 * 框架事件类型不得出现在本接口的签名上。
 *
 * <p><b>幂等与顺序</b>：实现方按派发发生的先后顺序接收留痕；
 * 同一次派发只产生一条留痕 —— 实现方<b>不</b>应因重试而重复记录。
 */
public interface SubAgentTraceSink {

    /**
     * 记录一次子智能体派发。
     *
     * @param runId        所属运行标识；不可为 {@code null} 或空白
     * @param subAgentName 被派发的子智能体标识；不可为 {@code null} 或空白
     * @throws IllegalArgumentException 参数为 {@code null} 或空白时抛出
     */
    void record(String runId, String subAgentName);
}
