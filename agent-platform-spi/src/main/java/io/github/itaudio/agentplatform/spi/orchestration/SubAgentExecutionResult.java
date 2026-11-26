package io.github.itaudio.agentplatform.spi.orchestration;

import java.util.Map;

/**
 * 子智能体执行结果 —— 「派发出去了吗、结果是什么、是不是超时」。
 *
 * <p><b>为什么「是否超时」是结果的一部分而不是异常</b>：
 * 超时是<b>可预期的业务结果</b>（子任务太慢），
 * 与「派发失败」不是一回事 ——
 * 调用方对二者的处置往往不同（超时可以重试或降级，派发失败通常要报故障）。
 * 混在异常里就得分支解析异常消息才能区分。
 *
 * <p><b>任务标识必须回传</b>：
 * 调用方要靠它发起取消与追踪 ——
 * 不回传就等于让调用方失去对已派发任务的<b>任何</b>控制力。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param taskId     派发标识；不可为空白
 * @param output     子智能体输出文本；可为空串
 * @param timedOut   是否因超时而结束
 * @param metadata   附加元数据；缺省时视为空映射
 */
public record SubAgentExecutionResult(
        String taskId,
        String output,
        boolean timedOut,
        Map<String, Object> metadata) {

    /**
     * 规范化构造：校验必填字段并冻结元数据映射。
     *
     * @throws IllegalArgumentException 任务标识为空白或元数据含空键空值时抛出
     */
    public SubAgentExecutionResult {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体执行结果的任务标识不能为空");
        }
        if (metadata != null) {
            for (Map.Entry<String, Object> entry : metadata.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("执行结果元数据的键名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("执行结果元数据的取值不能为空: " + entry.getKey());
                }
            }
        }
        taskId = taskId.trim();
        output = output == null ? "" : output;
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    /**
     * 构造一个正常完成的结果。
     *
     * @param taskId  派发标识
     * @param output  子智能体输出文本
     * @return 执行结果
     */
    public static SubAgentExecutionResult completed(String taskId, String output) {
        return new SubAgentExecutionResult(taskId, output, false, Map.of());
    }

    /**
     * 构造一个超时的结果。
     *
     * @param taskId 派发标识
     * @return 执行结果
     */
    public static SubAgentExecutionResult timedOut(String taskId) {
        return new SubAgentExecutionResult(taskId, "", true, Map.of());
    }
}
