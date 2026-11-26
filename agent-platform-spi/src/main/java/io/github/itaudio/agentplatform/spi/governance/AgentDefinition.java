package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;
import java.util.Objects;

/**
 * 智能体定义实体 —— 平台注册表中一个智能体的<b>身份</b>。
 *
 * <p><b>租户标识是实体的一部分</b>，不是附属字段：
 * 租户标识参与唯一性约束（同一租户下名称唯一，不同租户可同名），
 * 也参与索引 —— 这样切换到多租户时无需改表。
 *
 * <p>所有业务实体都携带 {@code tenantId}，
 * 且 {@code tenantId} 与业务键共同构成唯一性约束。
 *
 * @param tenantId  租户标识
 * @param name      智能体名称（同一租户下唯一）
 * @param owner     所有者主体标识
 * @param createdAt 创建时刻
 */
public record AgentDefinition(
        String tenantId,
        String name,
        String owner,
        Instant createdAt) {

    /**
     * 构造并校验定义实体。
     *
     * @param tenantId  租户标识
     * @param name      智能体名称
     * @param owner     所有者主体标识
     * @param createdAt 创建时刻
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public AgentDefinition {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("所有者主体标识不能为空");
        }
        Objects.requireNonNull(createdAt, "创建时刻不能为空");
    }
}
