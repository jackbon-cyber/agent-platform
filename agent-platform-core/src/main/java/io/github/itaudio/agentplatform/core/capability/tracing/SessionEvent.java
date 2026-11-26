package io.github.itaudio.agentplatform.core.capability.tracing;

/**
 * 会话内的一条有序事件。
 *
 * <p><b>用途</b>：供前端实时呈现 —— 文本增量、思考增量、
 * 工具调用起止、工具结果增量与子智能体事件。
 *
 * <p><b>必带运行标识</b>：每个事件都携带其所属的运行标识，
 * 使客户端能按运行归集；事件流本身按运行隔离。
 */
public final class SessionEvent {

    /** 事件类型。 */
    public enum Kind {
        /** 文本增量。 */
        TEXT_DELTA,
        /** 思考增量。 */
        THINKING_DELTA,
        /** 工具调用开始。 */
        TOOL_CALL_START,
        /** 工具调用结束。 */
        TOOL_CALL_END,
        /** 工具结果增量。 */
        TOOL_RESULT_DELTA,
        /** 子智能体事件。 */
        SUBAGENT_EVENT
    }

    /** 所属运行标识。 */
    private final String runId;

    /** 事件类型。 */
    private final Kind kind;

    /** 事件载荷。 */
    private final String payload;

    /** 工具调用标识；非工具事件为 {@code null}。 */
    private final String toolCallId;

    /** 工具名；非工具事件为 {@code null}。 */
    private final String toolName;

    /**
     * 构造事件。
     *
     * @param runId      所属运行标识
     * @param kind       事件类型
     * @param payload    事件载荷
     * @param toolCallId 工具调用标识
     * @param toolName   工具名
     */
    private SessionEvent(
            String runId, Kind kind, String payload, String toolCallId, String toolName) {
        this.runId = runId;
        this.kind = kind;
        this.payload = payload;
        this.toolCallId = toolCallId;
        this.toolName = toolName;
    }

    /**
     * 返回所属运行标识。
     *
     * @return 运行标识
     */
    public String runId() {
        return runId;
    }

    /**
     * 返回事件类型。
     *
     * @return 事件类型
     */
    public Kind kind() {
        return kind;
    }

    /**
     * 返回事件载荷。
     *
     * @return 事件载荷
     */
    public String payload() {
        return payload;
    }

    /**
     * 返回工具调用标识。
     *
     * @return 工具调用标识；非工具事件为 {@code null}
     */
    public String toolCallId() {
        return toolCallId;
    }

    /**
     * 返回工具名。
     *
     * @return 工具名；非工具事件为 {@code null}
     */
    public String toolName() {
        return toolName;
    }

    /**
     * 构造文本增量事件。
     *
     * @param runId   所属运行标识
     * @param delta   增量文本
     * @return 事件
     */
    public static SessionEvent textDelta(String runId, String delta) {
        return new SessionEvent(runId, Kind.TEXT_DELTA, delta, null, null);
    }

    /**
     * 构造思考增量事件。
     *
     * @param runId 所属运行标识
     * @param delta 增量文本
     * @return 事件
     */
    public static SessionEvent thinkingDelta(String runId, String delta) {
        return new SessionEvent(runId, Kind.THINKING_DELTA, delta, null, null);
    }

    /**
     * 构造工具调用开始事件。
     *
     * @param runId      所属运行标识
     * @param toolCallId 工具调用标识
     * @param toolName   工具名
     * @return 事件
     */
    public static SessionEvent toolCallStart(String runId, String toolCallId, String toolName) {
        return new SessionEvent(runId, Kind.TOOL_CALL_START, toolName, toolCallId, toolName);
    }

    /**
     * 构造工具调用结束事件。
     *
     * @param runId      所属运行标识
     * @param toolCallId 工具调用标识
     * @param toolName   工具名
     * @return 事件
     */
    public static SessionEvent toolCallEnd(String runId, String toolCallId, String toolName) {
        return new SessionEvent(runId, Kind.TOOL_CALL_END, toolName, toolCallId, toolName);
    }

    /**
     * 构造工具结果增量事件。
     *
     * @param runId      所属运行标识
     * @param toolCallId 工具调用标识
     * @param delta      结果增量
     * @return 事件
     */
    public static SessionEvent toolResultDelta(String runId, String toolCallId, String delta) {
        return new SessionEvent(runId, Kind.TOOL_RESULT_DELTA, delta, toolCallId, null);
    }

    /**
     * 构造子智能体事件。
     *
     * @param runId    所属运行标识
     * @param subAgent 子智能体标识
     * @return 事件
     */
    public static SessionEvent subagentEvent(String runId, String subAgent) {
        return new SessionEvent(runId, Kind.SUBAGENT_EVENT, subAgent, null, null);
    }

    @Override
    public String toString() {
        return "SessionEvent[runId=" + runId
                + ", kind=" + kind
                + ", payload=" + payload
                + ", toolCallId=" + toolCallId
                + ", toolName=" + toolName + "]";
    }
}
