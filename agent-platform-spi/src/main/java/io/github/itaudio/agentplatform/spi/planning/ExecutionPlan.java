package io.github.itaudio.agentplatform.spi.planning;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.recovery.ResumePlan;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 一次指令执行的步骤计划 —— 一等规划产物。
 *
 * <p><b>与框架内部计划分离</b>：框架可能有自己的执行循环，
 * 但平台侧的治理（审计、恢复、续跑）必须能回答「计划走到哪一步」。
 * 本类型承载这一层事实，不替代框架的执行机制。
 *
 * <p><b>已完成步骤只增不减</b>：推进通过新实例表达，
 * 已成功的步骤一律排除在续跑计划之外 —— 这是「不重跑」的硬保证。
 *
 * @param planId 计划标识
 * @param tenantId 租户标识
 * @param sessionId 所属会话
 * @param instructionId 所属指令
 * @param steps 有序步骤列表
 * @param completedStepIds 已完成步骤标识集合
 * @param version 乐观锁版本
 */
public record ExecutionPlan(
        String planId,
        String tenantId,
        String sessionId,
        String instructionId,
        List<PlanStep> steps,
        Set<String> completedStepIds,
        long version) {

    /** 构造并校验执行计划。 */
    public ExecutionPlan {
        if (planId == null || planId.isBlank()) {
            throw new IllegalArgumentException("执行计划标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("执行计划租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("执行计划会话标识不能为空");
        }
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("执行计划指令标识不能为空");
        }
        steps = steps == null ? List.of() : List.copyOf(steps);
        if (steps.isEmpty()) {
            throw new IllegalArgumentException("执行计划至少需要一步");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (PlanStep step : steps) {
            if (!seen.add(step.stepId())) {
                throw new IllegalArgumentException("计划步骤标识重复: " + step.stepId());
            }
        }
        completedStepIds = completedStepIds == null ? Set.of() : Set.copyOf(completedStepIds);
        if (version < 0) {
            throw new IllegalArgumentException("执行计划版本不能为负: " + version);
        }
    }

    /** 返回全部步骤标识（按计划顺序）。 */
    public List<String> stepIds() {
        List<String> ids = new ArrayList<>(steps.size());
        for (PlanStep step : steps) {
            ids.add(step.stepId());
        }
        return ids;
    }

    /** 尚未完成的步骤（保持计划顺序）。 */
    public List<PlanStep> pendingSteps() {
        List<PlanStep> pending = new ArrayList<>();
        for (PlanStep step : steps) {
            if (!completedStepIds.contains(step.stepId())) {
                pending.add(step);
            }
        }
        return List.copyOf(pending);
    }

    /** 是否全部完成。 */
    public boolean fullyCompleted() {
        return pendingSteps().isEmpty();
    }

    /**
     * 推进一步：返回已完成集合追加该步的新计划（版本 +1）。
     *
     * @param stepId 要标记完成的步骤
     * @return 推进后的计划
     * @throws IllegalArgumentException 步骤不存在或已完成时抛出
     */
    public ExecutionPlan withStepCompleted(String stepId) {
        if (stepId == null || !stepIds().contains(stepId.trim())) {
            throw new IllegalArgumentException("未知计划步骤: " + stepId);
        }
        if (completedStepIds.contains(stepId.trim())) {
            throw new IllegalArgumentException("计划步骤已完成，不得重复推进: " + stepId);
        }
        Set<String> completed = new LinkedHashSet<>(completedStepIds);
        completed.add(stepId.trim());
        return new ExecutionPlan(planId, tenantId, sessionId, instructionId,
                steps, completed, version + 1);
    }

    /**
     * 由本计划与调用流水推导续跑计划。
     *
     * <p>已成功步骤以调用流水为准并与计划已完成集合取并集，
     * 待续步骤排除其中任何一项 —— 检查点落后时也不会重跑已成功的步骤。
     *
     * @param calls 调用流水；不可为 {@code null}
     * @return 续跑计划
     */
    public ResumePlan deriveResumePlan(List<ToolCallRecord> calls) {
        if (calls == null) {
            throw new IllegalArgumentException("调用流水不能为空");
        }
        return ResumePlan.derive(null, calls, stepIds());
    }

    /** 流水中已成功（终结成功）的步骤标识。 */
    public static Set<String> succeededStepIds(List<ToolCallRecord> calls) {
        Set<String> succeeded = new LinkedHashSet<>();
        for (ToolCallRecord call : calls) {
            if (call.status() == ToolCallStatus.SUCCESS) {
                succeeded.add(call.stepId());
            }
        }
        return succeeded;
    }
}
