package io.github.itaudio.agentplatform.spi.audit;

import java.util.Optional;

/**
 * 装配快照的持久化与查询通道。
 *
 * <p>契约层只声明形状，不绑定任何存储技术栈 —— 内存实现放在 core，
 * 后续可替换为数据库实现而不影响调用方。
 */
public interface AssemblySnapshotStore {

    /**
     * 返回一个<b>空操作</b>的快照存储。
     *
     * <p>装配上下文用它表达"本次装配不记录快照" ——
     * 调用方无需判空，审计要么真的记、要么显式空操作，
     * 不存在"悄悄不记"这条隐式分支。
     *
     * @return 空操作快照存储
     */
    static AssemblySnapshotStore noop() {
        return NoopAssemblySnapshotStore.INSTANCE;
    }

    /**
     * 保存一次成功装配的快照。
     *
     * @param snapshot 装配快照
     */
    void save(AssemblySnapshot snapshot);

    /**
     * 记录一次装配失败。
     *
     * @param failure 失败记录
     */
    void recordFailure(AssemblyFailure failure);

    /**
     * 按智能体标识查询最近一次成功装配的快照。
     *
     * @param agentId 智能体标识
     * @return 快照；无记录时为空
     */
    Optional<AssemblySnapshot> findByAgentId(String agentId);
}
