package io.github.itaudio.agentplatform.core.audit;

import io.github.itaudio.agentplatform.spi.audit.AssemblyFailure;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshot;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存版装配快照存储。
 *
 * <p>线程安全 —— 装配可能发生在多个请求线程上。
 * 本实现只用于当前阶段；契约（{@link AssemblySnapshotStore}）不绑定存储技术栈，
 * 后续可替换为数据库实现而不影响调用方。
 */
public final class InMemoryAssemblySnapshotStore implements AssemblySnapshotStore {

    /** 智能体标识 → 最近一次成功装配的快照。 */
    private final Map<String, AssemblySnapshot> snapshots = new ConcurrentHashMap<>();

    /** 装配失败记录，按发生先后排列。 */
    private final List<AssemblyFailure> failures = Collections.synchronizedList(new ArrayList<>());

    /**
     * 保存一次成功装配的快照。
     *
     * @param snapshot 装配快照
     * @throws IllegalArgumentException 快照的智能体标识为 {@code null} 或空白时抛出
     */
    @Override
    public void save(AssemblySnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("装配快照不能为空");
        }
        String agentId = snapshot.agentId();
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("装配快照的智能体标识不能为空: " + agentId);
        }
        snapshots.put(agentId, snapshot);
    }

    @Override
    public void recordFailure(AssemblyFailure failure) {
        if (failure == null) {
            throw new IllegalArgumentException("装配失败记录不能为空");
        }
        failures.add(failure);
    }

    @Override
    public Optional<AssemblySnapshot> findByAgentId(String agentId) {
        if (agentId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshots.get(agentId));
    }

    /**
     * 返回全部失败记录，按发生先后排列。
     *
     * @return 失败记录列表
     */
    public List<AssemblyFailure> failures() {
        synchronized (failures) {
            return List.copyOf(failures);
        }
    }
}
