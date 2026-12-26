package io.github.itaudio.agentplatform.spi.governance.store;

/**
 * 会话乐观锁版本冲突。
 *
 * <p><b>它不是一个普通错误，而是一个指令</b>：收到它意味着
 * 「你手里的会话已被别人改过」—— 调用方必须<b>重新加载</b>、
 * <b>重新判定状态机是否仍允许该迁移</b>，再决定是否重试。
 *
 * <p><b>禁止盲目重放</b>：拿旧对象原样重试，等于把并发方的修改覆盖掉，
 * 正是乐观锁要防的那件事。
 *
 * <p>继承 {@link RuntimeException}：并发冲突是运行期事实，
 * 不是每个调用点都能处理，强迫声明只会导致空 catch。
 */
public class SessionRevisionConflictException extends RuntimeException {

    /** 会话标识。 */
    private final String sessionId;

    /** 调用方读取时的版本。 */
    private final long expectedRevision;

    /** 库中当前版本。 */
    private final long actualRevision;

    /**
     * 构造冲突异常。
     *
     * @param sessionId        会话标识
     * @param expectedRevision 调用方读取时的版本
     * @param actualRevision   库中当前版本
     */
    public SessionRevisionConflictException(
            String sessionId, long expectedRevision, long actualRevision) {
        super("会话 " + sessionId + " 版本冲突：期望 " + expectedRevision
                + "，实际 " + actualRevision + "。请重新加载并重新判定后再试。");
        this.sessionId = sessionId;
        this.expectedRevision = expectedRevision;
        this.actualRevision = actualRevision;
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
     * 调用方读取时的版本。
     *
     * @return 期望版本
     */
    public long expectedRevision() {
        return expectedRevision;
    }

    /**
     * 库中当前版本。
     *
     * @return 实际版本
     */
    public long actualRevision() {
        return actualRevision;
    }
}
