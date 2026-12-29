// d:\myproject\agent-platform\agent-platform-runtime\src\test\java\io\github\itaudio\agentplatform\runtime\store\PlanningTest.java
package io.github.itaudio.agentplatform.runtime.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.planning.TemplatePlanner;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.planning.ExecutionPlan;
import io.github.itaudio.agentplatform.spi.planning.PlanStep;
import io.github.itaudio.agentplatform.spi.planning.PlanStore;
import io.github.itaudio.agentplatform.spi.planning.Planner;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Planner / PlanStore 测试：模板生成、乐观版本冲突、已完成步骤不重跑。 */
class PlanningTest {

    /** 固定租户解析器。 */
    private static TenantFilter tenantFilter() {
        TenantResolver resolver = () -> "tenant-a";
        return new TenantFilter(resolver);
    }

    /** 待测计划：两步模板。 */
    private static ExecutionPlan templatePlan(Planner planner) {
        return planner.plan(new Planner.PlanRequest(
                "tenant-a", "session-1", "instruction-1", "处理订单异常",
                List.of(new PlanStep("s1", "tool-a", "查订单"),
                        new PlanStep("s2", "tool-b", "关订单"))));
    }

    @Test
    @DisplayName("happy path：模板规划生成有序计划并可保存推进")
    void templatePlanSaveAndAdvance() {
        PlanStore store = new InMemoryPlanStore(tenantFilter());
        ExecutionPlan plan = templatePlan(new TemplatePlanner());

        ExecutionPlan saved = store.save(plan);
        assertThat(saved.stepIds()).containsExactly("s1", "s2");
        assertThat(saved.version()).isZero();

        ExecutionPlan advanced = store.advanceStep(saved.planId(), "s1", 0L);
        assertThat(advanced.version()).isEqualTo(1L);
        assertThat(advanced.completedStepIds()).containsExactly("s1");
        assertThat(store.findBySessionAndInstruction("session-1", "instruction-1"))
                .contains(advanced);
    }

    @Test
    @DisplayName("failure path：版本冲突与重复保存显式失败")
    void optimisticVersionConflictFails() {
        PlanStore store = new InMemoryPlanStore(tenantFilter());
        ExecutionPlan saved = store.save(templatePlan(new TemplatePlanner()));
        store.advanceStep(saved.planId(), "s1", 0L);

        assertThatThrownBy(() -> store.advanceStep(saved.planId(), "s2", 0L))
                .isInstanceOf(PlanStore.PlanVersionConflictException.class);
        assertThatThrownBy(() -> store.save(saved))
                .isInstanceOf(PlanStore.PlanVersionConflictException.class);
    }

    @Test
    @DisplayName("failure path：已完成步骤不进入续跑计划")
    void completedStepsExcludedFromResumePlan() {
        ExecutionPlan saved = templatePlan(new TemplatePlanner()).withStepCompleted("s1");
        Instant now = Instant.now();
        ToolCallRecord succeeded = new ToolCallRecord(
                "call-1", "tenant-a", "session-1", "instruction-1", "s1", "tool-a",
                1, "{}", "{}", ToolCallStatus.SUCCESS, null, 1L, now, now);

        var resume = saved.deriveResumePlan(List.of(succeeded));

        assertThat(resume.completedStepIds()).contains("s1");
        assertThat(resume.resumableStepIds()).containsExactly("s2");
    }
}
