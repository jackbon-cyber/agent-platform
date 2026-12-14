package io.github.itaudio.agentplatform.spi.execution.store;

/**
 * 执行事实的乐观锁版本冲突。
 *
 * <p>收到它意味着「你手里的对象已被别人改过」：必须<b>重新加载</b>、
 * <b>重新判定</b>后再决定是否重试，禁止盲目重放。
 */
public class RevisionConflictException extends RuntimeException {

    /** 实体标识。 */
    private final String entityId;

    /** 期望版本。 */
    private final long expectedRevision;

    /** 实际版本。 */
    private final long actualRevision;

    /**
     * 构造冲突异常。
     *
     * @param entityId         实体标识
     * @param expectedRevision 期望版本
     * @param actualRevision   实际版本
     */
    public RevisionConflictException(String entityId, long expectedRevision, long actualRevision) {
        super("执行事实 " + entityId + " 版本冲突：期望 " + expectedRevision
                + "，实际 " + actualRevision + "。请重新加载并重新判定后再试。");
        this.entityId = entityId;
        this.expectedRevision = expectedRevision;
        this.actualRevision = actualRevision;
    }

    /**
     * 实体标识。
     *
     * @return 实体标识
     */
    public String entityId() {
        return entityId;
    }

    /**
     * 期望版本。
     *
     * @return 期望版本
     */
    public long expectedRevision() {
        return expectedRevision;
    }

    /**
     * 实际版本。
     *
     * @return 实际版本
     */
    public long actualRevision() {
        return actualRevision;
    }
}
