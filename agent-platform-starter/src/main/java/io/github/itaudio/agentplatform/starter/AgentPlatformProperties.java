package io.github.itaudio.agentplatform.starter;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Starter 配置属性 —— 配置前缀 {@code agent-platform}。
 *
 * <p><b>配置键要么真生效，要么不登记</b>（R-T5-5）：
 * 本类的每一个键都在自动配置里被读取并<b>实际影响行为</b>：
 * <ul>
 *   <li>{@code tenant-id} —— 租户过滤的口径；</li>
 *   <li>{@code session-turn-wait-millis} —— 并发请求是等待还是立即拒绝；</li>
 *   <li>{@code session-event-replay-limit} —— 事件流回放条数；</li>
 *   <li>{@code agent-name} / {@code agent-version} —— 默认装配的智能体与版本；
 *       两个键<b>都配置</b>时才产出 {@link DefaultAgent} Bean。</li>
 * </ul>
 *
 * @param tenantId                默认租户标识
 * @param sessionTurnWaitMillis   取会话轮次的最长等待毫秒数
 * @param sessionEventReplayLimit 会话事件流的回放条数
 * @param agentName               默认智能体名称
 * @param agentVersion            默认智能体版本
 */
@ConfigurationProperties(prefix = "agent-platform")
public record AgentPlatformProperties(
        String tenantId,
        Long sessionTurnWaitMillis,
        Integer sessionEventReplayLimit,
        String agentName,
        String agentVersion) {

    /** 默认租户标识。 */
    public static final String DEFAULT_TENANT_ID = "default";

    /** 默认轮次等待毫秒数。 */
    public static final long DEFAULT_TURN_WAIT_MILLIS = 5_000L;

    /** 默认事件回放条数。 */
    public static final int DEFAULT_EVENT_REPLAY_LIMIT = 1024;

    /**
     * 返回默认租户标识。
     *
     * @return 租户标识
     */
    public String tenantIdOrDefault() {
        return tenantId == null || tenantId.isBlank() ? DEFAULT_TENANT_ID : tenantId;
    }

    /**
     * 返回轮次等待毫秒数。
     *
     * @return 等待毫秒数
     */
    public long turnWaitMillisOrDefault() {
        return sessionTurnWaitMillis == null ? DEFAULT_TURN_WAIT_MILLIS : sessionTurnWaitMillis;
    }

    /**
     * 返回事件回放条数。
     *
     * @return 回放条数
     */
    public int eventReplayLimitOrDefault() {
        return sessionEventReplayLimit == null
                ? DEFAULT_EVENT_REPLAY_LIMIT
                : sessionEventReplayLimit;
    }

    /**
     * 返回默认智能体名称。
     *
     * <p><b>没有默认值</b>：默认智能体是<b>显式配置</b>才存在的东西 ——
     * 给它一个「默认名字」等于凭空造出一个不存在的智能体。
     *
     * @return 智能体名称；未配置时返回空串
     */
    public String agentNameOrDefault() {
        return agentName == null ? "" : agentName.trim();
    }

    /**
     * 返回默认智能体版本。
     *
     * @return 智能体版本；未配置时返回空串
     */
    public String agentVersionOrDefault() {
        return agentVersion == null ? "" : agentVersion.trim();
    }
}
