package io.github.itaudio.agentplatform.server.config;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 平台服务配置属性 —— 配置前缀 {@code agent-platform}。
 *
 * <p><b>配置键要么真生效，要么不登记</b>（R-T5-5）：
 * 本类中的每一个键都在装配时被读取并<b>实际影响行为</b> ——
 * {@code tenant-id} 决定租户过滤的口径，
 * {@code session.turn-wait-millis} 决定并发请求是等待还是拒绝，
 * {@code credential.key} 决定凭据加密的密钥，
 * {@code session.event-replay-limit} 决定事件流回放条数。
 * 没有任何"登记了但不起作用"的键。
 *
 * @param tenantId                 默认租户标识（单租户阶段的租户）
 * @param sessionTurnWaitMillis    取会话轮次的最长等待毫秒数；不大于零表示立即拒绝
 * @param sessionEventReplayLimit  会话事件流的回放条数
 * @param credentialKey            凭据加密密钥（Base64 编码）；为空时生成随机密钥
 * @param credentialKeyId          凭据加密密钥标识
 * @param deploymentProfile        部署单元 profile；为空时使用默认 profile
 */
@ConfigurationProperties(prefix = "agent-platform")
public record PlatformServerProperties(
        String tenantId,
        Long sessionTurnWaitMillis,
        Integer sessionEventReplayLimit,
        String credentialKey,
        String credentialKeyId,
        String deploymentProfile) {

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
     * 返回密钥标识。
     *
     * @return 密钥标识
     */
    public String credentialKeyIdOrDefault() {
        return credentialKeyId == null || credentialKeyId.isBlank()
                ? "default-key"
                : credentialKeyId;
    }

    /**
     * 返回部署单元 profile。
     *
     * <p><b>为什么解析失败要抛异常而不是回退默认值</b>：
     * profile 决定装配哪些端口实现 ——
     * 写错了却静默回退，平台看起来正常，只是少了几层能力，
     * 而这个差异要到运行期才暴露。宁可启动失败。
     *
     * @return 部署单元 profile
     * @throws IllegalArgumentException profile 标识非法时抛出
     */
    public DeploymentProfile deploymentProfileOrDefault() {
        return DeploymentProfile.fromValue(deploymentProfile);
    }
}
