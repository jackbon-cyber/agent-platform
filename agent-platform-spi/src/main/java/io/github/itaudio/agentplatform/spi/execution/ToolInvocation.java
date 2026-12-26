package io.github.itaudio.agentplatform.spi.execution;

import java.time.Instant;

/**
 * 一次外部工具调用的请求描述。
 *
 * <p><b>为什么不直接复用工具端口的方法签名</b>：
 * 本类型表达的是「这次调用的<b>身份</b>」—— 步骤、工具、入参、期限。
 * 幂等边界只需要这些事实，不需要知道工具是 MCP 还是本地技能。
 * 依赖具体工具端口会让防重逻辑绑死在某一种工具形态上。
 *
 * @param stepId    计划中的步骤标识
 * @param toolId    工具标识
 * @param inputArgs 入参（JSON 文本）
 * @param deadlineAt 调用期限；无限期时为 {@code null}
 */
public record ToolInvocation(
        String stepId,
        String toolId,
        String inputArgs,
        Instant deadlineAt) {

    /**
     * 构造并校验调用请求。
     *
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public ToolInvocation {
        if (stepId == null || stepId.isBlank()) {
            throw new IllegalArgumentException("步骤标识不能为空");
        }
        if (toolId == null || toolId.isBlank()) {
            throw new IllegalArgumentException("工具标识不能为空");
        }
        if (inputArgs == null) {
            throw new IllegalArgumentException("入参不能为空（无参数请用空 JSON 对象）");
        }
    }
}
