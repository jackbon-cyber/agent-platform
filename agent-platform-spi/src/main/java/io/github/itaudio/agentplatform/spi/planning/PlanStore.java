package io.github.itaudio.agentplatform.spi.planning;

import java.util.Optional;

/**
 * 执行计划存储契约 —— 乐观版本条件更新。
 *
 * <p>为什么版本冲突要显式失败：两个执行者同时推进同一步骤时，
 * 后到者若静默覆盖，先到者的完成事实就会丢失，
 * 恢复时可能重跑已成功的步骤。冲突必须摆到明面上。
 */
public interface PlanStore {

    /**
     * 保存新计划（版本必须为 0 且计划标识不存在时插入）。
     *
     * @param plan 执行计划
     * @return 保存后的计划
     * @throws PlanVersionConflictException 版本冲突或标识已存在时抛出
     */
    ExecutionPlan save(ExecutionPlan plan);

    /**
     * 按计划标识查询（租户隔离由实现强制注入）。
     *
     * @param planId 计划标识
     * @return 执行计划；不存在或跨租户时为空
     */
    Optional<ExecutionPlan> find(String planId);

    /**
     * 按会话与指令查询计划。
     *
     * @param sessionId 会话标识
     * @param instructionId 指令标识
     * @return 执行计划；不存在时为空
     */
    Optional<ExecutionPlan> findBySessionAndInstruction(String sessionId, String instructionId);

    /**
     * 以期望版本推进一个步骤。
     *
     * @param planId 计划标识
     * @param stepId 要完成的步骤
     * @param expectedVersion 期望版本
     * @return 推进后的计划（版本 +1）
     * @throws PlanVersionConflictException 版本不匹配时抛出
     * @throws IllegalArgumentException 计划或步骤不存在时抛出
     */
    ExecutionPlan advanceStep(String planId, String stepId, long expectedVersion);

    /** 计划版本冲突异常（可定位）。 */
    final class PlanVersionConflictException extends RuntimeException {

        /** 以消息构造。 */
        public PlanVersionConflictException(String message) {
            super(message);
        }
    }
}
