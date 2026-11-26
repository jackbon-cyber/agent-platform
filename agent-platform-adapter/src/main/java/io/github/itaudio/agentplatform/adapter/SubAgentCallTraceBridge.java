package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import java.util.List;
import java.util.Map;

/**
 * 子智能体调用留痕桥接 —— 把框架的子智能体派发动作翻译成平台留痕。
 *
 * <p><b>为什么需要它</b>：子智能体的实际派发由框架的子智能体中间件完成
 * （{@code agent_spawn} / {@code agent_send} 工具），平台侧看不到框架对象。
 * 但治理要求「子任务失败可定位到具体子智能体」——
 * 若不留痕，一次子任务失败只剩一句「运行失败」，无从定位是哪个子智能体出的问题。
 *
 * <p><b>翻译的是事实，不是业务语义</b>：本桥接只回答
 * 「<b>哪个运行派了哪个子智能体</b>」，不解释任务内容、不判断成败 ——
 * 成败由框架的工具结果承载，平台侧另有通道。
 *
 * <p><b>框架类型不出 adapter 包</b>：本类为<b>包级可见</b>
 * （与 {@link SubAgentBridge} 同理 —— 它的方法签名含框架类型）。
 *
 * <p><b>为什么读「行动输入」而不是「工具调用事件」</b>：
 * 框架的 {@code ToolCallStartEvent} 只带<b>工具名与调用标识</b>，<b>不带入参</b> ——
 * 而「被派发的是哪个子智能体」恰恰在入参里
 * （{@code agent_spawn} 的 {@code agent_id}）。
 * 框架的 {@code ActingInput} 携带本轮的 {@link ToolUseBlock} 清单，
 * 每个块都带完整入参 —— 那是唯一能定位到具体子智能体的入口。
 *
 * <p><b>为什么不用「子智能体暴露」事件</b>：{@code SubagentExposedEvent}
 * 只在子智能体<b>对用户可见</b>时触发（框架的 {@code exposeToUser} 为真）——
 * 而平台默认把子智能体设为不可见（不可见是更安全的一侧），
 * 若以该事件为留痕依据，绝大多数派发将<b>一条留痕都不产生</b>，
 * 治理承诺就成了空话。派发动作本身对每一次派发都成立。
 */
final class SubAgentCallTraceBridge {

    /** 框架的子智能体派发工具名 —— 模型派发子智能体时调用的工具。 */
    static final String SPAWN_TOOL_NAME = "agent_spawn";

    /** 框架的子智能体续话工具名 —— 向既有子智能体追加消息。 */
    static final String SEND_TOOL_NAME = "agent_send";

    /** 框架的子智能体清单工具名。 */
    static final String LIST_TOOL_NAME = "agent_list";

    /** {@code agent_spawn} 的入参键：被派发的子智能体<b>声明名</b>。 */
    static final String SPAWN_ARGUMENT_AGENT_ID = "agent_id";

    /** {@code agent_send} 的入参键：子智能体标签。 */
    static final String SEND_ARGUMENT_LABEL = "label";

    /** {@code agent_send} 的入参键：子智能体运行期句柄。 */
    static final String SEND_ARGUMENT_AGENT_KEY = "agent_key";

    /**
     * 子智能体标识的入参键顺序 —— 按<b>可定位性</b>排序。
     *
     * <p>{@code agent_id} 是声明名（与平台侧 {@code SubAgentDeclaration#name()} 一致），
     * 正是治理面要定位的那个标识，因此排在最前。
     * {@code agent_key} 是运行期句柄（形如 {@code agent:...}），
     * 只标识一次具体实例 —— 排在最后，仅作兜底。
     */
    static final List<String> SUBAGENT_IDENTIFIER_ARGUMENTS =
            List.of(SPAWN_ARGUMENT_AGENT_ID, SEND_ARGUMENT_LABEL, SEND_ARGUMENT_AGENT_KEY);

    /** 留痕的出口。 */
    private final SubAgentTraceSink sink;

    /**
     * 构造留痕桥接。
     *
     * @param sink 留痕出口；不可为 {@code null}
     */
    SubAgentCallTraceBridge(SubAgentTraceSink sink) {
        if (sink == null) {
            throw new IllegalArgumentException("子智能体留痕出口不能为空");
        }
        this.sink = sink;
    }

    /**
     * 把一轮行动中的子智能体派发动作翻译为平台留痕并投递。
     *
     * <p><b>一次行动可含多次派发</b>（并行派发多个子智能体）——
     * 本方法按工具调用在输入中的出现顺序逐条记录，
     * 留痕的先后与派发的先后一致。
     *
     * @param actingInput 本轮的工具调用清单；可为 {@code null}（不产生留痕）
     * @param runId       所属运行标识；为空时<b>不产生留痕</b>
     */
    void translate(ActingInput actingInput, String runId) {
        if (actingInput == null || runId == null || runId.isBlank()) {
            // 无运行标识的留痕无法归集到任何一次运行 —— 那样的留痕不可用。
            return;
        }
        for (ToolUseBlock toolCall : actingInput.toolCalls()) {
            String subAgentName = resolveSubAgentName(toolCall);
            if (subAgentName == null) {
                continue;
            }
            sink.record(runId, subAgentName);
        }
    }

    /**
     * 从一次工具调用中解析被派发的子智能体标识。
     *
     * @param toolCall 工具调用块；可为 {@code null}
     * @return 子智能体标识；该调用不是子智能体派发、或无法定位时为 {@code null}
     */
    private static String resolveSubAgentName(ToolUseBlock toolCall) {
        if (toolCall == null) {
            return null;
        }
        String toolName = toolCall.getName();
        if (!SPAWN_TOOL_NAME.equals(toolName) && !SEND_TOOL_NAME.equals(toolName)) {
            return null;
        }
        Map<String, Object> input = toolCall.getInput();
        if (input == null || input.isEmpty()) {
            return null;
        }
        for (String argumentName : SUBAGENT_IDENTIFIER_ARGUMENTS) {
            Object value = input.get(argumentName);
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty()) {
                return text;
            }
        }
        return null;
    }
}
