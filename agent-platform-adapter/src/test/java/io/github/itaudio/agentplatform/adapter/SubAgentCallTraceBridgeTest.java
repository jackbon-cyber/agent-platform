package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 子智能体调用留痕桥接的行为守护。
 *
 * <p><b>守护的核心命题</b>：一次「派了哪个子智能体」的事实，
 * 必须能被翻译成平台留痕，且<b>翻译不出定位信息时不产生留痕</b> ——
 * 指向不明的留痕看似有记录，实际无法用于定位，反而稀释了留痕的可信度。
 */
class SubAgentCallTraceBridgeTest {

    @Test
    @DisplayName("派发子智能体时必须产生留痕，且携带子智能体标识")
    void spawnCallProducesTraceWithSubAgentName() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(actingInput(toolCall(
                SubAgentCallTraceBridge.SPAWN_TOOL_NAME,
                Map.of(SubAgentCallTraceBridge.SPAWN_ARGUMENT_AGENT_ID, "researcher"))),
                "run-1");

        assertThat(sink.records).containsExactly("run-1/researcher");
    }

    @Test
    @DisplayName("一次行动含多次派发时必须逐条留痕，且顺序与派发顺序一致")
    void multipleSpawnsProduceTracesInDispatchOrder() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(actingInput(
                toolCall(SubAgentCallTraceBridge.SPAWN_TOOL_NAME,
                        Map.of(SubAgentCallTraceBridge.SPAWN_ARGUMENT_AGENT_ID, "first")),
                toolCall(SubAgentCallTraceBridge.SPAWN_TOOL_NAME,
                        Map.of(SubAgentCallTraceBridge.SPAWN_ARGUMENT_AGENT_ID, "second"))),
                "run-1");

        assertThat(sink.records).containsExactly("run-1/first", "run-1/second");
    }

    @Test
    @DisplayName("非子智能体工具调用不得产生留痕")
    void ordinaryToolCallProducesNoTrace() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(actingInput(toolCall("query_order", Map.of("orderId", "o-1"))), "run-1");

        assertThat(sink.records).isEmpty();
    }

    @Test
    @DisplayName("无法定位子智能体时不得产生留痕 —— 指向不明的留痕会稀释可信度")
    void unresolvableSubAgentProducesNoTrace() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        // 入参里没有子智能体标识 —— 无法定位到具体是哪个子智能体。
        bridge.translate(actingInput(toolCall(
                SubAgentCallTraceBridge.SPAWN_TOOL_NAME, Map.of("task", "整理季度数据"))), "run-1");
        // 入参为空 —— 同样无法定位。
        bridge.translate(actingInput(toolCall(SubAgentCallTraceBridge.SPAWN_TOOL_NAME, Map.of())),
                "run-1");

        assertThat(sink.records).isEmpty();
    }

    @Test
    @DisplayName("无运行标识时不得产生留痕 —— 无法归集到任何一次运行的留痕不可用")
    void missingRunIdProducesNoTrace() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(actingInput(toolCall(
                SubAgentCallTraceBridge.SPAWN_TOOL_NAME,
                Map.of(SubAgentCallTraceBridge.SPAWN_ARGUMENT_AGENT_ID, "researcher"))),
                null);

        assertThat(sink.records).isEmpty();
    }

    @Test
    @DisplayName("续话工具以标签定位子智能体")
    void sendCallResolvesSubAgentByLabel() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(actingInput(toolCall(
                SubAgentCallTraceBridge.SEND_TOOL_NAME,
                Map.of(SubAgentCallTraceBridge.SEND_ARGUMENT_LABEL, "研究助手"))), "run-1");

        assertThat(sink.records).containsExactly("run-1/研究助手");
    }

    @Test
    @DisplayName("声明名优先于运行期句柄 —— 治理面要定位的是声明名")
    void declarationNameTakesPrecedenceOverRuntimeHandle() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put(SubAgentCallTraceBridge.SPAWN_ARGUMENT_AGENT_ID, "researcher");
        input.put(SubAgentCallTraceBridge.SEND_ARGUMENT_AGENT_KEY, "agent:abc123");

        bridge.translate(actingInput(toolCall(SubAgentCallTraceBridge.SPAWN_TOOL_NAME, input)),
                "run-1");

        assertThat(sink.records).containsExactly("run-1/researcher");
    }

    @Test
    @DisplayName("空行动输入不得产生留痕")
    void emptyActingInputProducesNoTrace() {
        RecordingSink sink = new RecordingSink();
        SubAgentCallTraceBridge bridge = new SubAgentCallTraceBridge(sink);

        bridge.translate(new ActingInput(List.of()), "run-1");
        bridge.translate(null, "run-1");

        assertThat(sink.records).isEmpty();
    }

    @Test
    @DisplayName("留痕出口不能为空")
    void nullSinkIsRejected() {
        assertThatThrownBy(() -> new SubAgentCallTraceBridge(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("留痕出口");
    }

    /**
     * 构造一次行动的工具调用清单。
     *
     * @param toolCalls 工具调用块清单
     * @return 行动输入
     */
    private static ActingInput actingInput(ToolUseBlock... toolCalls) {
        return new ActingInput(List.of(toolCalls));
    }

    /**
     * 构造一个工具调用块。
     *
     * @param name 工具名
     * @param input 工具入参
     * @return 工具调用块
     */
    private static ToolUseBlock toolCall(String name, Map<String, Object> input) {
        return new ToolUseBlock("call-1", name, input);
    }

    /**
     * 记录留痕的测试替身。
     */
    private static final class RecordingSink implements SubAgentTraceSink {

        /** 已记录的留痕，格式为「运行标识/子智能体标识」。 */
        private final List<String> records = new ArrayList<>();

        @Override
        public void record(String runId, String subAgentName) {
            records.add(runId + "/" + subAgentName);
        }
    }
}
