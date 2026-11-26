package io.github.itaudio.agentplatform.spi.orchestration;

/**
 * 子智能体任务句柄 —— 派发之后、结果回收之前的「任务身份」。
 *
 * <p><b>为什么需要这个类型</b>：
 * 派发与结果回收是两步，调用方在派发返回后立刻就需要一个东西
 * 来标识「我派发的那个任务」——
 * 那是后续等待结果与取消的入口。
 * 没有它，取消能力在同步模型下无处落地。
 *
 * <p><b>它只承载身份，不承载行为</b>：
 * 句柄里没有「等待」「取消」的方法 ——
 * 那两件事是<b>端口</b>的职责（因为它们要求端口知道执行环境），
 * 而句柄只是一张身份证。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param taskId     任务标识；不可为空白
 * @param subAgentName 被派发的子智能体名称；不可为空白
 */
public record SubAgentTaskHandle(String taskId, String subAgentName) {

    /**
     * 规范化构造：校验必填字段并去除首尾空白。
     *
     * @throws IllegalArgumentException 任务标识或子智能体名称为空白时抛出
     */
    public SubAgentTaskHandle {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("子智能体任务标识不能为空");
        }
        if (subAgentName == null || subAgentName.isBlank()) {
            throw new IllegalArgumentException("子智能体名称不能为空");
        }
        taskId = taskId.trim();
        subAgentName = subAgentName.trim();
    }
}
