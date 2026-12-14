package io.github.itaudio.agentplatform.spi.execution;

/**
 * 发件箱事件的投递状态。
 *
 * <p><b>只有两种状态</b>：待发送与已发送。
 * 失败不是独立状态 —— 失败的事件仍然是待发送，只是尝试次数增加了。
 * 若把失败做成第三种状态，投递器就必须额外处理「失败要不要再试」，
 * 而答案永远是要：发件箱的语义就是「直到发出去为止」。
 */
public enum OutboxStatus {

    /** 待发送：投递器会取出并推送。 */
    PENDING,

    /** 已发送：不再被取出。 */
    SENT
}
