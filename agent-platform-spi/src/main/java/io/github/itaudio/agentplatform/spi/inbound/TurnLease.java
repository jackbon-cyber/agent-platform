package io.github.itaudio.agentplatform.spi.inbound;

import java.time.Instant;

/**
 * 会话 Turn 租约 —— 同一会话在任一时刻至多一个活跃 Turn。
 *
 * <p><b>为什么是租约而不是永久锁</b>：执行进程可能崩溃；
 * 带到期时刻的租约允许恢复流程在失效后安全回收，而不是永久卡死会话。
 *
 * @param leaseId       租约标识
 * @param tenantId      租户标识
 * @param sessionId     会话标识
 * @param instructionId 指令标识
 * @param owner         持有者标识（执行实例）
 * @param priority      本次 Turn 优先级
 * @param acquiredAt    获取时刻
 * @param expiresAt     到期时刻
 * @param releasedAt    释放时刻；活跃时为 {@code null}
 */
public record TurnLease(
        String leaseId,
        String tenantId,
        String sessionId,
        String instructionId,
        String owner,
        TurnPriority priority,
        Instant acquiredAt,
        Instant expiresAt,
        Instant releasedAt) {

    /** 租约标识前缀。 */
    public static final String LEASE_ID_PREFIX = "lease-";

    /**
     * 在给定时刻是否仍活跃。
     *
     * @param now 当前时刻
     * @return 未释放且未到期返回 {@code true}
     */
    public boolean isActive(Instant now) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        return releasedAt == null && !now.isAfter(expiresAt);
    }

    /**
     * 是否已过期但仍未释放。
     *
     * @param now 当前时刻
     * @return 到期未释放返回 {@code true}
     */
    public boolean isExpired(Instant now) {
        if (now == null) {
            throw new IllegalArgumentException("当前时刻不能为空");
        }
        return releasedAt == null && now.isAfter(expiresAt);
    }

    /**
     * 释放租约。
     *
     * @param at 释放时刻
     * @return 已释放的租约
     * @throws IllegalStateException 已释放时抛出
     */
    public TurnLease release(Instant at) {
        if (releasedAt != null) {
            throw new IllegalStateException("租约已释放: " + leaseId);
        }
        return new TurnLease(leaseId, tenantId, sessionId, instructionId, owner,
                priority, acquiredAt, expiresAt, at);
    }
}
