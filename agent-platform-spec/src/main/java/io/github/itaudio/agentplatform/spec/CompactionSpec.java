package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * 上下文压缩策略 —— 何时触发压缩、压缩后保留多少消息。
 *
 * <p><b>为什么平台定义里需要这一段</b>：既有格式用
 * {@code compaction.triggerMessages} / {@code compaction.keepMessages}
 * 表达上下文压缩策略，而互操作要求转换 SHALL <b>保留上下文压缩策略</b>。
 * 若平台定义无处安放，转换就只能丢弃它 —— 那是语义不等价。
 *
 * <p><b>与会话策略的关系</b>：会话策略（{@link SessionPolicy}）管的是
 * 「一个会话能跑多久、能跑多少轮」；上下文压缩策略管的是
 * 「会话上下文涨到多大时压缩、压缩后留多少」。
 * 两者是<b>不同</b>的语义，因此各自独立成段而不是互相折叠。
 *
 * @param triggerMessages 触发压缩的消息条数；为空表示不限制
 * @param keepMessages    压缩后保留的消息条数；为空表示不限制
 */
public record CompactionSpec(
        Integer triggerMessages,
        Integer keepMessages) {

    /**
     * 缺省的触发条数。
     */
    public static final int DEFAULT_TRIGGER_MESSAGES = 40;

    /**
     * 缺省的保留条数。
     */
    public static final int DEFAULT_KEEP_MESSAGES = 10;

    /**
     * 规范化构造：两个字段缺省时以缺省值补齐。
     */
    @JsonCreator
    public CompactionSpec {
        triggerMessages = triggerMessages == null ? DEFAULT_TRIGGER_MESSAGES : triggerMessages;
        keepMessages = keepMessages == null ? DEFAULT_KEEP_MESSAGES : keepMessages;
    }

    /**
     * 规范化：字段为 {@code null} 时以缺省值补齐。
     *
     * @return 字段齐备的压缩策略
     */
    public CompactionSpec normalized() {
        return new CompactionSpec(triggerMessages, keepMessages);
    }
}
