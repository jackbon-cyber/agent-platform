package io.github.itaudio.agentplatform.spi.audit;

import java.util.Optional;

/**
 * 空操作的装配快照存储 —— 所有方法都不做任何事。
 *
 * <p>作为 {@link AssemblySnapshotStore#noop()} 的实现，使"不记录快照"成为
 * <b>显式</b>的选择而非隐式的 null 分支。
 */
final class NoopAssemblySnapshotStore implements AssemblySnapshotStore {

    /** 唯一实例 —— 空操作实现无状态，可安全共享。 */
    static final NoopAssemblySnapshotStore INSTANCE = new NoopAssemblySnapshotStore();

    private NoopAssemblySnapshotStore() {
    }

    @Override
    public void save(AssemblySnapshot snapshot) {
        // 空操作：不记录
    }

    @Override
    public void recordFailure(AssemblyFailure failure) {
        // 空操作：不记录
    }

    @Override
    public Optional<AssemblySnapshot> findByAgentId(String agentId) {
        return Optional.empty();
    }
}
