package io.github.itaudio.agentplatform.spi.inbound;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Turn 租约存储端口 —— 每会话单 Turn 独占与过期回收的契约。
 *
 * <p><b>原子性要求</b>：{@link #acquire} 必须由存储的唯一约束保证
 * 同一会话同时只有一条未释放租约；过期租约由 {@link #expiredLeases} 交给恢复流程回收。
 */
public interface TurnLeaseStore {

    /**
     * 查询会话当前的活跃租约。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @param now       当前时刻
     * @return 活跃租约；不存在或已过期时为空
     */
    Optional<TurnLease> activeLease(String tenantId, String sessionId, Instant now);

    /**
     * 尝试获取租约。
     *
     * @param lease 待获取租约；不可为 {@code null}
     * @param now   当前时刻
     * @return 成功时返回已获取租约
     * @throws IllegalStateException 会话已有活跃租约时抛出
     */
    TurnLease acquire(TurnLease lease, Instant now);

    /**
     * 释放租约。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @param leaseId   租约标识
     * @param now       释放时刻
     * @return 释放后的租约
     * @throws IllegalStateException 租约不存在或已释放时抛出
     */
    TurnLease release(String tenantId, String sessionId, String leaseId, Instant now);

    /**
     * 列出所有已过期但未释放的租约，供恢复流程回收。
     *
     * @param now 当前时刻
     * @return 过期租约列表
     */
    List<TurnLease> expiredLeases(Instant now);

    /**
     * 强制回收一条过期租约（不执行重放，仅释放独占权）。
     *
     * @param leaseId 租约标识
     * @param now     回收时刻
     * @return 已回收的租约
     * @throws IllegalStateException 租约不存在、未过期或已释放时抛出
     */
    TurnLease reclaimExpired(String leaseId, Instant now);
}
