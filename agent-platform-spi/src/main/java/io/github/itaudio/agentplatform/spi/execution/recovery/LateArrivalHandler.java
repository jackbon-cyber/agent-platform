package io.github.itaudio.agentplatform.spi.execution.recovery;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.MessageKind;
import io.github.itaudio.agentplatform.spi.execution.MessageSenderType;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import java.time.Clock;
import java.time.Instant;

/**
 * 迟到事实处置器 —— 让终态<b>不可逆</b>。
 *
 * <p><b>迟到的事实在现实中很常见</b>：用户已取消，工具两秒后才回；
 * 会话已失败，检查点才写进来。它们不该被丢弃，也不该被应用。
 *
 * <p><b>处置规则：留痕但不改结论</b>
 * <ul>
 *   <li>写一条审计消息（保留真相）；</li>
 *   <li>会话状态不变（终态是已对外承诺的事实）；</li>
 *   <li>调用流水不变（不复活、不重复副作用）。</li>
 * </ul>
 *
 * <p><b>为什么不直接丢弃</b>：审计需要知道「曾经发生过」。
 * 丢弃会让事后追查出现无法解释的空白。
 */
public final class LateArrivalHandler {

    /** 执行存储。 */
    private final ExecutionStore store;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造处置器。
     *
     * @param store 执行存储；不可为 {@code null}
     * @param clock 时钟；不可为 {@code null}
     */
    public LateArrivalHandler(ExecutionStore store, Clock clock) {
        if (store == null) {
            throw new IllegalArgumentException("执行存储不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.store = store;
        this.clock = clock;
    }

    /**
     * 处理一条迟到的工具回调。
     *
     * @param session      当前会话
     * @param recordId     迟到结果对应的调用流水
     * @param lateOutput   迟到的结果载荷
     * @param sequence     审计消息序号（会话内单调递增）
     * @return 处置结论
     * @throws IllegalStateException 会话不存在时抛出
     */
    public LateArrivalOutcome handleLateToolCallback(
            AgentSession session, String recordId, String lateOutput, long sequence) {
        if (session == null) {
            throw new IllegalArgumentException("会话不能为空");
        }
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("调用流水标识不能为空");
        }
        Instant now = Instant.now(clock);

        if (!session.isTerminal()) {
            // 会话仍活跃：这不是迟到，应由正常路径处理。
            return LateArrivalOutcome.NOT_LATE;
        }

        // 流水提供指令归属；查不到也不影响留痕（归属写空）。
        String instructionId = store.findCall(recordId)
                .map(ToolCallRecord::instructionId)
                .orElse(null);

        // 留痕：审计消息保留真相，但不改任何结论。
        store.appendMessage(new Message(
                "late-" + recordId + "-" + sequence,
                session.tenantId(),
                session.sessionId(),
                instructionId,
                sequence,
                MessageSenderType.SYSTEM,
                MessageKind.TOOL_CALL_RESULT,
                "{\"lateCallbackOf\":\"" + recordId + "\",\"terminalState\":\""
                        + session.state() + "\",\"applied\":false,\"output\":" + quote(lateOutput) + "}",
                now));

        return LateArrivalOutcome.RECORDED_ONLY;
    }

    /**
     * 处理一个迟到的检查点。
     *
     * @param session  当前会话
     * @param snapshot 迟到快照
     * @return 是否被接收
     * @throws IllegalStateException 会话不存在时抛出
     */
    public boolean handleLateCheckpoint(AgentSession session, AgentStateSnapshot snapshot) {
        if (session == null) {
            throw new IllegalArgumentException("会话不能为空");
        }
        if (snapshot == null) {
            throw new IllegalArgumentException("快照不能为空");
        }
        if (!snapshot.sessionId().equals(session.sessionId())) {
            throw new IllegalArgumentException("快照不属于该会话: " + snapshot.sessionId());
        }
        if (session.isTerminal()) {
            // 终态会话不再接受检查点：它已经没有「下一步」可恢复。
            return false;
        }
        store.saveSnapshot(snapshot);
        return true;
    }

    /**
     * 处理一条迟到的调用结果。
     *
     * @param session 当前会话
     * @param record  调用流水
     * @return 是否允许应用
     */
    public boolean handleLateCallResult(AgentSession session, ToolCallRecord record) {
        if (session == null || record == null) {
            throw new IllegalArgumentException("会话与流水不能为空");
        }
        if (session.isTerminal()) {
            // 终态下不应用：不复活调用、不重复副作用。
            return false;
        }
        if (record.status().isFinal()) {
            // 已有结论的调用不得被改写。
            return false;
        }
        return true;
    }

    /**
     * 把文本转成 JSON 字符串字面量。
     *
     * @param text 文本
     * @return JSON 字面量
     */
    private static String quote(String text) {
        if (text == null) {
            return "null";
        }
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r") + "\"";
    }

    /**
     * 迟到回调的处置结论。
     */
    public enum LateArrivalOutcome {

        /** 会话仍活跃：不是迟到，走正常路径。 */
        NOT_LATE,

        /** 会话已终结：只留痕，不改结论。 */
        RECORDED_ONLY
    }
}
