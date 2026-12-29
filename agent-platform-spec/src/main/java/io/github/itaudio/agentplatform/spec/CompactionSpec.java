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
 * <p><b>P2-1 Token 预算触发</b>：{@code triggerTokens} 优先于
 * {@code triggerMessages}（缺省参考 100,000 Token）；
 * 旧的按条数阈值继续生效，向后兼容。
 *
 * @param triggerMessages 触发压缩的消息条数；为空表示不限制
 * @param keepMessages    压缩后保留的消息条数；为空表示不限制
 * @param triggerTokens   触发压缩的 Token 预算；为空表示不限制
 * @param keepRecentUserMessages 压缩后保留的最近面向用户消息条数；为空表示沿用 {@code keepMessages}
 */
public record CompactionSpec(
        Integer triggerMessages,
        Integer keepMessages,
        Integer triggerTokens,
        Integer keepRecentUserMessages) {

    /** 缺省的触发条数。 */
    public static final int DEFAULT_TRIGGER_MESSAGES = 40;

    /** 缺省的保留条数。 */
    public static final int DEFAULT_KEEP_MESSAGES = 10;

    /** 缺省的 Token 触发预算 —— 参考 100,000 Token 缓存有效窗口。 */
    public static final int DEFAULT_TRIGGER_TOKENS = 100_000;

    /** 缺省的面向用户消息保留条数。 */
    public static final int DEFAULT_KEEP_RECENT_USER_MESSAGES = 10;

    /**
     * 规范化构造：两个字段缺省时以缺省值补齐。
     */
    @JsonCreator
    public CompactionSpec {
        triggerMessages = triggerMessages == null ? DEFAULT_TRIGGER_MESSAGES : triggerMessages;
        keepMessages = keepMessages == null ? DEFAULT_KEEP_MESSAGES : keepMessages;
        // Token 预算不默认塞值：旧定义只配了条数阈值时，不得突然按 100k Token 触发。
        triggerTokens = triggerTokens == null ? null : triggerTokens;
        keepRecentUserMessages = keepRecentUserMessages == null
                ? DEFAULT_KEEP_RECENT_USER_MESSAGES : keepRecentUserMessages;
    }

    /**
     * 两参数兼容构造 —— 与既有调用方完全兼容。
     *
     * @param triggerMessages 触发压缩的消息条数
     * @param keepMessages    压缩后保留的消息条数
     */
    public CompactionSpec(Integer triggerMessages, Integer keepMessages) {
        this(triggerMessages, keepMessages, null, null);
    }

    /**
     * 规范化：字段为 {@code null} 时以缺省值补齐。
     *
     * @return 字段齐备的压缩策略
     */
    public CompactionSpec normalized() {
        return new CompactionSpec(triggerMessages, keepMessages, triggerTokens, keepRecentUserMessages);
    }

    /**
     * 是否启用了 Token 预算触发。
     *
     * @return 启用返回 {@code true}
     */
    public boolean tokenBudgetEnabled() {
        return triggerTokens != null && triggerTokens > 0;
    }
}
