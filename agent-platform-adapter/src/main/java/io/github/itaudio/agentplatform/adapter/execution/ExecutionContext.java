package io.github.itaudio.agentplatform.adapter.execution;

/**
 * 执行上下文 —— 一次调用归属的租户、会话与指令。
 *
 * <p><b>为什么显式传递而不是从线程上下文取</b>：
 * 幂等键由这几个标识共同决定，它们必须能被单元测试直接构造与断言。
 * 藏在隐式上下文里会让「键算错了」这类问题只能在集成环境里暴露。
 *
 * @param tenantId      租户标识
 * @param sessionId     会话标识
 * @param instructionId 指令标识
 */
public record ExecutionContext(String tenantId, String sessionId, String instructionId) {

    /**
     * 构造并校验上下文。
     *
     * @throws IllegalArgumentException 任一项缺失时抛出
     */
    public ExecutionContext {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("指令标识不能为空");
        }
    }
}
