package io.github.itaudio.agentplatform.spi.planning;

import java.util.List;

/**
 * 规划器端口 —— 把任务目标拆解为有序步骤计划。
 *
 * <p>为什么规划是一等端口而不是埋在执行循环里：规划结果需要被审计、
 * 被恢复、被人工检视。若它只是循环内部的临时变量，
 * 「计划走到哪一步」就永远没有答案，恢复只能靠猜。
 */
public interface Planner {

    /**
     * 规划一次执行的步骤计划。
     *
     * @param request 规划请求
     * @return 执行计划
     * @throws IllegalArgumentException 请求非法时抛出
     */
    ExecutionPlan plan(PlanRequest request);

    /**
     * 规划请求。
     *
     * @param tenantId 租户标识
     * @param sessionId 会话标识
     * @param instructionId 指令标识
     * @param goal 任务目标原话
     * @param steps 期望的步骤序列（模板实现按此生成；模型实现可忽略并自行拆解）
     */
    record PlanRequest(
            String tenantId,
            String sessionId,
            String instructionId,
            String goal,
            List<PlanStep> steps) {

        /** 构造并校验规划请求。 */
        public PlanRequest {
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("规划请求租户标识不能为空");
            }
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("规划请求会话标识不能为空");
            }
            if (instructionId == null || instructionId.isBlank()) {
                throw new IllegalArgumentException("规划请求指令标识不能为空");
            }
            if (goal == null || goal.isBlank()) {
                throw new IllegalArgumentException("规划请求任务目标不能为空");
            }
            steps = steps == null ? List.of() : List.copyOf(steps);
        }
    }
}
