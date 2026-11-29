package io.github.itaudio.agentplatform.adapter.loop.memory;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 闭环任务表的内存态实现 —— 降级实现。
 *
 * <p><b>为什么需要降级实现</b>：
 * 降级实现存在的意义是「依赖不可用时服务仍可继续」。
 * 没有它，PostgreSQL 不可用时整个闭环能力直接不可用 ——
 * 而闭环此时仍可跑，只是状态存在内存里、进程退出即丢。
 *
 * <p><b>必须如实声明降级</b>：
 * {@link #capability()} 声明 {@code degraded = "true"} ——
 * 装配期据此判定「当前装配的是降级实现」，运行期可据此提示用户
 * 「状态不会持久化」，而不必依赖实现类名做判断。
 *
 * <p><b>为什么它仍然保持追加式语义</b>：
 * 降级的是<b>持久性</b>，不是<b>数据模型</b>。
 * 若降级实现允许覆盖状态记录，那么「首次失败记录永不被覆盖」这条性质
 * 就只在生产环境成立 —— 而开发与测试环境恰恰是最容易暴露这类问题的环境。
 * 降级实现必须与生产实现<b>同语义</b>，否则本地跑通不代表线上跑通。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class InMemoryLoopTaskTableAdapter implements LoopTaskTablePort {

    /** 实现标识 —— 装配期按此选定实现。 */
    public static final String IMPLEMENTATION_ID =
            PortImplementationIds.LOOP_TASK_TABLE_IN_MEMORY;

    /** 端口标识 —— 闭环任务表的可插拔边界标识。 */
    public static final String PORT_ID = LoopTaskTablePort.PORT_ID;

    /**
     * 任务项标识 → 状态记录列表。
     *
     * <p>用 {@link ConcurrentHashMap} 而非 {@link java.util.HashMap}：
     * 闭环的四个角色可能并发推进不同任务项。
     */
    private final Map<String, List<LoopStateRecord>> records = new ConcurrentHashMap<>();

    /**
     * 任务项标识 → 版本绑定。
     */
    private final Map<String, VersionBinding> bindings = new ConcurrentHashMap<>();

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(PortCapability.DEGRADED, "true"));
    }

    @Override
    public void appendStateRecord(String taskId, LoopStateRecord record) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (record == null) {
            throw new IllegalArgumentException("状态记录不能为空");
        }
        String key = taskId.trim();
        records.computeIfAbsent(key, ignored -> new ArrayList<>()).add(record);
    }

    @Override
    public List<LoopStateRecord> trajectory(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        return List.copyOf(records.getOrDefault(taskId.trim(), List.of()));
    }

    @Override
    public LoopStateRecord currentState(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        List<LoopStateRecord> list = records.getOrDefault(taskId.trim(), List.of());
        return list.isEmpty() ? null : list.get(list.size() - 1);
    }

    @Override
    public List<String> findTasks(LoopState state, LoopRole role) {
        List<String> taskIds = new ArrayList<>();
        for (Map.Entry<String, List<LoopStateRecord>> entry : records.entrySet()) {
            List<LoopStateRecord> list = entry.getValue();
            if (list.isEmpty()) {
                continue;
            }
            // 按「当前状态」匹配 —— 当前状态即最新一条记录。
            // 若按「历史上出现过该状态」匹配，流转过的任务项会被反复捞出。
            LoopStateRecord latest = list.get(list.size() - 1);
            boolean stateMatch = state == null || latest.state() == state;
            boolean roleMatch = role == null || latest.role() == role;
            if (stateMatch && roleMatch) {
                taskIds.add(entry.getKey());
            }
        }
        return List.copyOf(taskIds);
    }

    @Override
    public void bindVersion(String taskId, VersionBinding binding) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (binding == null) {
            throw new IllegalArgumentException("版本绑定不能为空");
        }
        bindings.put(taskId.trim(), binding);
    }

    @Override
    public VersionBinding versionBinding(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        return bindings.get(taskId.trim());
    }
}
