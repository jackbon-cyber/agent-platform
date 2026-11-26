package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;

/**
 * 会话策略。
 *
 * <p>定义缺省时使用 {@link #defaults()} 的安全默认值（非 null），避免调用方判空。
 */
public record SessionPolicy(
        Long timeout,
        Integer maxTurns,
        Integer historyWindow,
        Boolean persistent) {

    /**
     * 会话超时的缺省值：30 分钟（毫秒）。
     */
    public static final long DEFAULT_TIMEOUT = 30L * 60L * 1000L;

    /**
     * 最大轮次的缺省值。
     */
    public static final int DEFAULT_MAX_TURNS = 50;

    /**
     * 历史窗口的缺省值。
     */
    public static final int DEFAULT_HISTORY_WINDOW = 20;

    /**
     * 是否允许跨会话的缺省值：否（会话结束即销毁，不跨会话保留）。
     */
    public static final boolean DEFAULT_PERSISTENT = false;

    /**
     * 规范化构造：任一字段缺省时以缺省值补齐。
     */
    @JsonCreator
    public SessionPolicy {
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        maxTurns = maxTurns == null ? DEFAULT_MAX_TURNS : maxTurns;
        historyWindow = historyWindow == null ? DEFAULT_HISTORY_WINDOW : historyWindow;
        persistent = persistent == null ? DEFAULT_PERSISTENT : persistent;
    }

    /**
     * 返回缺省会话策略。
     *
     * @return 安全默认值的会话策略
     */
    public static SessionPolicy defaults() {
        return new SessionPolicy(
                DEFAULT_TIMEOUT,
                DEFAULT_MAX_TURNS,
                DEFAULT_HISTORY_WINDOW,
                DEFAULT_PERSISTENT);
    }

    /**
     * 规范化：任一字段为 null 时以缺省值补齐。
     *
     * @return 字段齐备的会话策略
     */
    public SessionPolicy normalized() {
        return new SessionPolicy(timeout, maxTurns, historyWindow, persistent);
    }
}
