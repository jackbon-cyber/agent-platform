package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 智能体共享关系实体 —— 记录"某智能体的某版本共享给了某主体"。
 *
 * <p><b>共享关系被记录</b>：共享一经建立即成为持久记录，
 * 可按被授权主体反查"我能看到哪些智能体"，
 * 也可在审计中追溯授权动作。
 *
 * @param tenantId   租户标识
 * @param agentName  智能体名称
 * @param version    被共享的版本；空串表示共享全部版本
 * @param grantee    被授权主体标识
 * @param grantedBy  授权者主体标识
 * @param grantedAt  授权时刻
 */
public record AgentShare(
        String tenantId,
        String agentName,
        String version,
        String grantee,
        String grantedBy,
        Instant grantedAt) {

    /**
     * 构造并校验共享关系实体。
     *
     * @param tenantId  租户标识
     * @param agentName 智能体名称
     * @param version   被共享的版本
     * @param grantee   被授权主体标识
     * @param grantedBy 授权者主体标识
     * @param grantedAt 授权时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public AgentShare {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (version == null) {
            throw new IllegalArgumentException("被共享的版本不能为 null");
        }
        if (grantee == null || grantee.isBlank()) {
            throw new IllegalArgumentException("被授权主体标识不能为空");
        }
        if (grantedBy == null || grantedBy.isBlank()) {
            throw new IllegalArgumentException("授权者主体标识不能为空");
        }
        if (grantedAt == null) {
            throw new IllegalArgumentException("授权时刻不能为空");
        }
    }

    /**
     * 判断本条共享是否覆盖给定版本。
     *
     * <p>版本为空串表示"共享全部版本"。
     *
     * @param candidateVersion 待判断的版本
     * @return 覆盖时为 {@code true}
     */
    public boolean covers(String candidateVersion) {
        return version.isBlank() || version.equals(candidateVersion);
    }
}
