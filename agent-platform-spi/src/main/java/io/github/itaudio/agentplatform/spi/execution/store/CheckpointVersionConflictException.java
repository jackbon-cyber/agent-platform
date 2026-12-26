package io.github.itaudio.agentplatform.spi.execution.store;

/**
 * 检查点版本过期。
 *
 * <p>快照<b>不是缓存</b>：它有自己的持久化事实源与版本策略。
 * 收到本异常意味着「你手里的快照比库里的旧」，
 * 直接写入就会用过期状态覆盖更新的执行进度 ——
 * 恢复守护据此从错误的位置续跑，甚至重复执行已完成的步骤。
 *
 * <p>正确处置：重新读取最新快照，重新计算后再提交。
 */
public class CheckpointVersionConflictException extends RuntimeException {

    /** 会话标识。 */
    private final String sessionId;

    /** 指令标识。 */
    private final String instructionId;

    /** 期望的检查点版本。 */
    private final long expectedVersion;

    /** 实际的检查点版本。 */
    private final long actualVersion;

    /**
     * 构造冲突异常。
     *
     * @param sessionId       会话标识
     * @param instructionId   指令标识
     * @param expectedVersion 期望版本
     * @param actualVersion   实际版本
     */
    public CheckpointVersionConflictException(
            String sessionId, String instructionId, long expectedVersion, long actualVersion) {
        super("快照版本过期：会话 " + sessionId + " 指令 " + instructionId
                + " 期望 " + expectedVersion + "，实际 " + actualVersion
                + "。过期快照不得覆盖更新的执行状态。");
        this.sessionId = sessionId;
        this.instructionId = instructionId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    /**
     * 会话标识。
     *
     * @return 会话标识
     */
    public String sessionId() {
        return sessionId;
    }

    /**
     * 指令标识。
     *
     * @return 指令标识
     */
    public String instructionId() {
        return instructionId;
    }

    /**
     * 期望版本。
     *
     * @return 期望版本
     */
    public long expectedVersion() {
        return expectedVersion;
    }

    /**
     * 实际版本。
     *
     * @return 实际版本
     */
    public long actualVersion() {
        return actualVersion;
    }
}
