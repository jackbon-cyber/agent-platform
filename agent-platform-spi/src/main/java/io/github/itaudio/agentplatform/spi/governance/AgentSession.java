package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 会话实体 —— 一次智能体交互的上下文载体。
 *
 * <p>会话<b>关联到具体的智能体与版本</b>：即便智能体后续发布了新版本，
 * 既有会话仍绑定在它创建时的那一版上 —— 否则"续用"续的就不是同一件事了。
 *
 * <p><b>状态机</b>：{@code ACTIVE} → {@code TERMINATED}。
 * 终止是<b>单向</b>的：终止后拒绝新输入，且状态不再回到 {@code ACTIVE}。
 *
 * @param tenantId     租户标识
 * @param sessionId    会话标识（全局唯一）
 * @param agentName    绑定的智能体名称
 * @param version      绑定的智能体版本
 * @param userId       发起会话的主体标识
 * @param state        会话状态
 * @param createdAt    创建时刻
 * @param terminatedAt 终止时刻；未终止时为 {@code null}
 */
public record AgentSession(
        String tenantId,
        String sessionId,
        String agentName,
        String version,
        String userId,
        SessionState state,
        Instant createdAt,
        Instant terminatedAt) {

    /**
     * 构造并校验会话实体。
     *
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param agentName     智能体名称
     * @param version       智能体版本
     * @param userId        主体标识
     * @param state         会话状态
     * @param createdAt     创建时刻
     * @param terminatedAt  终止时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public AgentSession {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("会话绑定的智能体名称不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("会话绑定的智能体版本不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("会话主体标识不能为空");
        }
        if (state == null) {
            throw new IllegalArgumentException("会话状态不能为空");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("会话创建时刻不能为空");
        }
    }

    /**
     * 产出一个已终止的副本。
     *
     * @param terminatedAt 终止时刻
     * @return 终止后的会话实体
     */
    public AgentSession terminatedCopy(Instant terminatedAt) {
        return new AgentSession(
                tenantId, sessionId, agentName, version, userId,
                SessionState.TERMINATED, createdAt, terminatedAt);
    }
}
