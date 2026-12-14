package io.github.itaudio.agentplatform.spi.execution.recovery;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 续跑计划 —— 说明「从哪继续、哪些步骤绝不再跑」。
 *
 * <p><b>为什么同时需要检查点与调用流水</b>：
 * 只用检查点会漏掉「检查点之后发起、随后成功」的调用；
 * 只用流水又不知道计划走到哪一步。
 * 两者的<b>并集</b>才是既不重跑也不漏跑的依据。
 *
 * <p><b>已成功的步骤一律排除</b>：这是「不重跑」的硬保证，
 * 哪怕检查点落后于事实，也不会把成功的步骤再发一次。
 *
 * @param planCursor        计划游标（已完成到的步数）
 * @param completedStepIds  已完成步骤（来自成功流水）
 * @param pendingCallIds    待处理调用
 * @param resumableStepIds  待续步骤（<b>保持计划顺序</b>）
 * @param source            计划的来源说明（审计用）
 */
public record ResumePlan(
        int planCursor,
        Set<String> completedStepIds,
        Set<String> pendingCallIds,
        List<String> resumableStepIds,
        String source) {

    /**
     * 构造并冻结集合。
     *
     * <p><b>待续步骤用列表而不是集合</b>：执行是有顺序的，
     * 用无序集合会让恢复按哈希顺序跑（先第 4 步再第 3 步）。
     * 这类错误在小规模测试里看不出来，只在真正的多步计划里出错。
     */
    public ResumePlan {
        if (planCursor < 0) {
            throw new IllegalArgumentException("计划游标不能为负: " + planCursor);
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("计划来源不能为空");
        }
        completedStepIds = completedStepIds == null ? Set.of() : Set.copyOf(completedStepIds);
        pendingCallIds = pendingCallIds == null ? Set.of() : Set.copyOf(pendingCallIds);
        resumableStepIds = resumableStepIds == null ? List.of() : List.copyOf(resumableStepIds);
    }

    /**
     * 是否可以继续跑。
     *
     * @return 有待续步骤返回 {@code true}
     */
    public boolean hasWork() {
        return !resumableStepIds.isEmpty();
    }

    /**
     * 由检查点与调用流水推导续跑计划。
     *
     * @param snapshot 最新检查点；可为 {@code null}
     * @param calls    该指令下的调用流水
     * @param plannedStepIds 计划中的全部步骤标识（按顺序）
     * @return 续跑计划
     */
    public static ResumePlan derive(
            AgentStateSnapshot snapshot,
            List<ToolCallRecord> calls,
            List<String> plannedStepIds) {
        if (calls == null) {
            throw new IllegalArgumentException("调用流水不能为空");
        }
        if (plannedStepIds == null || plannedStepIds.isEmpty()) {
            throw new IllegalArgumentException("计划步骤不能为空");
        }

        // 1. 已完成的步骤：以成功流水为准（比检查点更可信）。
        Set<String> completed = new LinkedHashSet<>();
        Set<String> pending = new LinkedHashSet<>();
        for (ToolCallRecord call : calls) {
            if (call.status() == ToolCallStatus.SUCCESS) {
                completed.add(call.stepId());
            } else if (!call.status().isFinal()
                    || call.status() == ToolCallStatus.UNKNOWN
                    || call.status() == ToolCallStatus.TIMEOUT) {
                // 未完成、未知、超时都算「待处理」：它们需要被续跑或查证，而不是被忘记。
                pending.add(call.recordId());
            }
        }

        // 2. 检查点只是下界：它可能落后于事实，因此与流水取并集。
        int cursor = snapshot == null ? 0 : snapshot.planCursor();
        if (snapshot != null) {
            pending.addAll(snapshot.pendingCallIds());
        }
        int effectiveCursor = Math.max(cursor, completed.size());

        // 3. 待续步骤：游标之后、且不在已完成集合里。
        List<String> resumable = new ArrayList<>();
        for (int index = 0; index < plannedStepIds.size(); index++) {
            String stepId = plannedStepIds.get(index);
            if (index < effectiveCursor) {
                continue;
            }
            if (completed.contains(stepId)) {
                // 硬保证：已成功的步骤绝不再跑。
                continue;
            }
            resumable.add(stepId);
        }

        String source = snapshot == null
                ? "以成功调用流水为准（无检查点）"
                : "检查点 v" + snapshot.checkpointVersion() + " 与调用流水取并集";
        return new ResumePlan(
                effectiveCursor, completed, pending, resumable, source);
    }
}
