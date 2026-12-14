package io.github.itaudio.agentplatform.spi.observability;

import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import java.util.ArrayList;
import java.util.List;

/**
 * 追踪采集器 —— 把执行流水聚合成可观测的追踪。
 *
 * <p><b>为什么从流水派生而不是让调用方埋点</b>：
 * 埋点会漏（新代码忘了加），而流水是执行的事实记录，本来就必须写。
 * 从事实派生追踪，等于「有执行就一定有追踪」。
 *
 * <p><b>隐私边界在这里</b>：只取流水的元数据（步骤、工具、状态、时间），
 * 入参与输出<b>不进入</b>跨度。需要看内容时，必须显式经 {@link RedactionPolicy}。
 */
public final class ExecutionTraceCollector {

    /** 提示词版本字段在业务变量里的键名。 */
    public static final String PROMPT_VERSION_KEY = "promptVersionId";

    private ExecutionTraceCollector() {
    }

    /**
     * 由调用流水聚合出追踪。
     *
     * <p>首个流水作为根跨度，其余挂在其下：
     * 一次指令的执行在时间上是围绕同一条主线展开的。
     *
     * @param traceId         追踪标识
     * @param calls           调用流水（按创建时刻）
     * @param promptVersionId 提示词版本标识；可为 {@code null}
     * @return 追踪
     */
    public static ExecutionTrace fromCalls(
            String traceId, List<ToolCallRecord> calls, String promptVersionId) {
        if (calls == null) {
            throw new IllegalArgumentException("调用流水不能为空（无流水请传空列表）");
        }
        if (calls.isEmpty()) {
            return new ExecutionTrace(traceId, List.of());
        }
        List<ToolCallRecord> ordered = new ArrayList<>(calls);
        ordered.sort(java.util.Comparator.comparing(ToolCallRecord::createdAt));

        String rootSpanId = spanIdOf(ordered.get(0));
        List<ExecutionSpan> spans = new ArrayList<>();
        for (ToolCallRecord call : ordered) {
            String spanId = spanIdOf(call);
            spans.add(new ExecutionSpan(
                    spanId,
                    spanId.equals(rootSpanId) ? null : rootSpanId,
                    call.stepId(),
                    call.toolId(),
                    promptVersionId,
                    call.createdAt(),
                    // 未完成时以更新时刻作为结束：追踪不能因为调用还没回来而缺失。
                    call.updatedAt(),
                    call.status()));
        }
        return new ExecutionTrace(traceId, spans);
    }

    /**
     * 由流水推导跨度标识。
     *
     * @param call 流水
     * @return 跨度标识
     */
    private static String spanIdOf(ToolCallRecord call) {
        return "span-" + call.recordId();
    }
}
