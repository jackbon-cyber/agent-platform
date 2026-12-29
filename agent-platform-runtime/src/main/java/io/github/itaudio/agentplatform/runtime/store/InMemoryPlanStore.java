// d:\myproject\agent-platform\agent-platform-runtime\src\main\java\io\github\itaudio\agentplatform\runtime\store\InMemoryPlanStore.java
package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.planning.ExecutionPlan;
import io.github.itaudio.agentplatform.spi.planning.PlanStore;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 进程内执行计划存储 —— 计划的乐观版本条件更新在此发生。
 *
 * <p>为什么版本冲突要显式失败：两个执行者同时推进同一步骤时，
 * 后到者若静默覆盖，先到者的完成事实就会丢失，
 * 恢复时可能重跑已成功的步骤。冲突必须摆到明面上。
 */
public final class InMemoryPlanStore implements PlanStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 「租户|计划标识」 → 执行计划。 */
    private final Map<String, ExecutionPlan> plans = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryPlanStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized ExecutionPlan save(ExecutionPlan plan) {
        if (plan == null) {
            throw new IllegalArgumentException("执行计划不能为空");
        }
        String tenantId = tenantFilter.currentTenant();
        ExecutionPlan scoped = inTenant(plan, tenantId);
        String existingKey = key(tenantId, scoped.planId());
        if (plans.containsKey(existingKey)) {
            throw new PlanVersionConflictException("计划标识已存在: " + scoped.planId());
        }
        if (scoped.version() != 0) {
            throw new PlanVersionConflictException(
                    "新计划版本必须为 0，当前版本: " + scoped.version());
        }
        plans.put(existingKey, scoped);
        return scoped;
    }

    @Override
    public synchronized Optional<ExecutionPlan> find(String planId) {
        if (planId == null || planId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(plans.get(key(tenantFilter.currentTenant(), planId.trim())));
    }

    @Override
    public synchronized Optional<ExecutionPlan> findBySessionAndInstruction(
            String sessionId, String instructionId) {
        String tenantId = tenantFilter.currentTenant();
        for (ExecutionPlan plan : plans.values()) {
            if (tenantId.equals(plan.tenantId())
                    && plan.sessionId().equals(sessionId)
                    && plan.instructionId().equals(instructionId)) {
                return Optional.of(plan);
            }
        }
        return Optional.empty();
    }

    @Override
    public synchronized ExecutionPlan advanceStep(
            String planId, String stepId, long expectedVersion) {
        ExecutionPlan current = find(planId)
                .orElseThrow(() -> new IllegalArgumentException("计划不存在: " + planId));
        if (current.version() != expectedVersion) {
            throw new PlanVersionConflictException(
                    "计划版本冲突: 期望版本 " + expectedVersion + "，当前版本 " + current.version());
        }
        ExecutionPlan advanced = current.withStepCompleted(stepId);
        plans.put(key(current.tenantId(), current.planId()), advanced);
        return advanced;
    }

    /** 强制把计划归属到当前租户，杜绝跨租户写入。 */
    private static ExecutionPlan inTenant(ExecutionPlan plan, String tenantId) {
        if (tenantId.equals(plan.tenantId())) {
            return plan;
        }
        return new ExecutionPlan(plan.planId(), tenantId, plan.sessionId(), plan.instructionId(),
                plan.steps(), plan.completedStepIds(), plan.version());
    }

    /**
     * 构造唯一键。
     *
     * @param tenantId 租户标识
     * @param planId   计划标识
     * @return 唯一键
     */
    private static String key(String tenantId, String planId) {
        return tenantId + "|" + planId;
    }
}
