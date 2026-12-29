// d:\myproject\agent-platform\agent-platform-core\src\main\java\io\github\itaudio\agentplatform\core\planning\TemplatePlanner.java
package io.github.itaudio.agentplatform.core.planning;

import io.github.itaudio.agentplatform.spi.planning.ExecutionPlan;
import io.github.itaudio.agentplatform.spi.planning.PlanStep;
import io.github.itaudio.agentplatform.spi.planning.Planner;
import java.util.List;
import java.util.UUID;

/**
 * 模板规划器 —— 按请求给定的步骤序列生成执行计划。
 *
 * <p>为什么模板规划仍需显式存在：确定性模板计划可审计、可复现；
 * 模型规划是后续增强，不能因为「暂时只有模板」就把规划埋进执行循环。
 * 本实现只做一件事——把已声明的步骤落成一等计划对象并保存，
 * 不假装自己理解了任务语义。
 */
public final class TemplatePlanner implements Planner {

    /** 最小计划的默认步骤标识（请求未给出步骤时）。 */
    public static final String DEFAULT_STEP_ID = "step-1";

    @Override
    public ExecutionPlan plan(PlanRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("规划请求不能为空");
        }
        List<PlanStep> steps = request.steps();
        if (steps.isEmpty()) {
            steps = List.of(new PlanStep(DEFAULT_STEP_ID, "", request.goal()));
        }
        return new ExecutionPlan(
                "plan-" + UUID.randomUUID(),
                request.tenantId(),
                request.sessionId(),
                request.instructionId(),
                steps,
                java.util.Set.of(),
                0L);
    }
}
