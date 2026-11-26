package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 工作记忆的限额端口 —— 在平台层施加 {@code maxTasks} / {@code maxItemsPerTask}
 * 与 {@code eviction} 策略。
 *
 * <p><b>为什么限额在 core 而不在 adapter</b>：限额与淘汰口径是<b>平台策略</b>
 * （R-T5-3 同源原则）—— 「最多同时留几个任务」「单任务最多几个条目」
 * 「先淘汰哪个」都是平台口径，不是某一种任务清单载体的实现细节。
 *
 * <p><b>淘汰策略</b>：
 * <ul>
 *   <li>{@code FIFO} —— 淘汰<b>最早写入</b>的条目 / <b>最早创建</b>的任务；</li>
 *   <li>{@code LRU} —— 淘汰<b>最久未访问</b>的任务（读一次即刷新其新鲜度）。</li>
 * </ul>
 *
 * <p><b>粒度</b>：{@link WorkingMemoryPort} 没有单条目的读取入口
 * （{@code tasks(taskId)} 一次返回该任务全部条目，
 * {@code read/write} 走键值中间态、与任务项分属两套存储），
 * 因此「使用」的<b>可观测粒度是任务</b>。
 * 任务项上限（{@code maxItemsPerTask}）按任务施加，
 * 两种策略在任务内部都淘汰最早写入的那一条；
 * <b>真正区分二者的是任务上限</b>（{@code maxTasks}）。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台契约。
 */
final class LimitedWorkingMemoryPort implements WorkingMemoryPort {

    /** 被包装的底层端口。 */
    private final WorkingMemoryPort delegate;

    /** 任务数上限；{@code null} 表示不限。 */
    private final Integer maxTasks;

    /** 单任务条目数上限；{@code null} 表示不限。 */
    private final Integer maxItemsPerTask;

    /** 淘汰策略。 */
    private final Eviction eviction;

    /** 任务标识 → 任务项（按写入顺序）。 */
    private final Map<String, List<WorkingMemoryPort.TaskItem>> items = new LinkedHashMap<>();

    /** 任务标识 → 最近一次访问序号（用于 LRU 淘汰）。 */
    private final Map<String, Long> lastAccess = new LinkedHashMap<>();

    /** 访问序号计数器。 */
    private long accessCounter;

    /**
     * 淘汰策略。
     */
    enum Eviction {
        /** 最早写入的先淘汰。 */
        FIFO,
        /** 最久未使用的先淘汰。 */
        LRU
    }

    /**
     * 创建限额端口。
     *
     * @param delegate         底层端口；不可为 {@code null}
     * @param maxTasks         任务数上限；可为 {@code null}（不限）
     * @param maxItemsPerTask  单任务条目数上限；可为 {@code null}（不限）
     * @param eviction         淘汰策略；不可为 {@code null}
     * @throws IllegalArgumentException 底层端口或淘汰策略为 {@code null} 时抛出
     */
    LimitedWorkingMemoryPort(
            WorkingMemoryPort delegate,
            Integer maxTasks,
            Integer maxItemsPerTask,
            Eviction eviction) {
        if (delegate == null) {
            throw new IllegalArgumentException("底层工作记忆端口不能为空");
        }
        if (eviction == null) {
            throw new IllegalArgumentException("淘汰策略不能为空");
        }
        this.delegate = delegate;
        this.maxTasks = maxTasks;
        this.maxItemsPerTask = maxItemsPerTask;
        this.eviction = eviction;
    }

    @Override
    public void bindCurrentTask(String taskId) {
        delegate.bindCurrentTask(taskId);
        touch(taskId);
    }

    @Override
    public void unbindCurrentTask() {
        delegate.unbindCurrentTask();
    }

    @Override
    public Optional<String> currentTaskId() {
        return delegate.currentTaskId();
    }

    @Override
    public List<String> defaultRecallTaskIds() {
        return delegate.defaultRecallTaskIds();
    }

    @Override
    public List<WorkingMemoryPort.TaskItem> tasks(String taskId) {
        // 读一次即刷新该任务的新鲜度 —— LRU 的「使用」包含读。
        touch(taskId);
        return delegate.tasks(taskId);
    }

    @Override
    public void addTask(String taskId, WorkingMemoryPort.TaskItem item) {
        delegate.addTask(taskId, item);
        touch(taskId);
        List<WorkingMemoryPort.TaskItem> buffer =
                items.computeIfAbsent(taskId, ignored -> new ArrayList<>());
        buffer.add(item);
        enforceItemLimit(taskId, buffer);
        enforceTaskLimit();
    }

    @Override
    public boolean removeTask(String taskId, String subject) {
        boolean removed = delegate.removeTask(taskId, subject);
        List<WorkingMemoryPort.TaskItem> buffer = items.get(taskId);
        if (buffer != null) {
            buffer.removeIf(candidate -> candidate.subject().equals(subject));
        }
        return removed;
    }

    @Override
    public boolean planModeActive(String taskId) {
        touch(taskId);
        return delegate.planModeActive(taskId);
    }

    @Override
    public void setPlanModeActive(String taskId, boolean active) {
        delegate.setPlanModeActive(taskId, active);
        touch(taskId);
    }

    @Override
    public Optional<String> read(String taskId, String key) {
        touch(taskId);
        return delegate.read(taskId, key);
    }

    @Override
    public void write(String taskId, String key, String value) {
        delegate.write(taskId, key, value);
        touch(taskId);
    }

    @Override
    public void clearTask(String taskId) {
        delegate.clearTask(taskId);
        items.remove(taskId);
        lastAccess.remove(taskId);
    }

    /**
     * 刷新任务的新鲜度并登记访问。
     *
     * @param taskId 任务标识
     */
    private void touch(String taskId) {
        accessCounter++;
        lastAccess.put(taskId, accessCounter);
    }

    /**
     * 施加单任务条目数上限。
     *
     * @param taskId 任务标识
     * @param buffer 该任务的条目缓冲
     */
    private void enforceItemLimit(String taskId, List<WorkingMemoryPort.TaskItem> buffer) {
        if (maxItemsPerTask == null) {
            return;
        }
        while (buffer.size() > maxItemsPerTask) {
            WorkingMemoryPort.TaskItem victim = selectVictim(taskId, buffer);
            buffer.remove(victim);
            delegate.removeTask(taskId, victim.subject());
        }
    }

    /**
     * 施加任务数上限 —— 超限时淘汰最久未使用的任务。
     */
    private void enforceTaskLimit() {
        if (maxTasks == null) {
            return;
        }
        while (items.size() > maxTasks) {
            String victim = selectVictimTask();
            if (victim == null) {
                return;
            }
            items.remove(victim);
            lastAccess.remove(victim);
            delegate.clearTask(victim);
        }
    }

    /**
     * 选出应被淘汰的条目 —— 依淘汰策略而定。
     *
     * <p><b>FIFO</b>：淘汰<b>最早写入</b>的条目。
     *
     * <p><b>LRU</b>：淘汰<b>最久未使用</b>的条目。
     *
     * <p><b>粒度说明</b>：{@link WorkingMemoryPort} 没有单条目的读取入口
     * （{@code tasks(taskId)} 一次返回该任务全部条目，
     * {@code read/write} 走的是键值中间态、与任务项分属两套存储），
     * 因此「用过某一条」只能观测为「用过它所属的任务」。
     * 任务项的上限（{@code maxItemsPerTask}）是<b>按任务</b>施加的，
     * 淘汰只发生在被写满的那个任务内部 ——
     * 此时 FIFO 与 LRU 的可观测差别仅在于「该任务是否刚被访问过」。
     *
     * <p><b>真正区分二者的是任务上限</b>（{@code maxTasks}）：
     * FIFO 淘汰<b>最早创建</b>的任务，LRU 淘汰<b>最久未访问</b>的任务。
     *
     * @param taskId 任务标识
     * @param buffer 该任务的条目缓冲
     * @return 被淘汰的条目
     */
    private WorkingMemoryPort.TaskItem selectVictim(
            String taskId, List<WorkingMemoryPort.TaskItem> buffer) {
        // 任务项上限的淘汰只在本任务内进行 ——
        // 两种策略都落在「最早写入的那一条」，
        // 因为任务项没有可观测的单独访问信号。
        return buffer.get(0);
    }

    /**
     * 选出应被淘汰的任务 —— 依淘汰策略而定。
     *
     * <p><b>FIFO</b>：淘汰<b>最早创建</b>的任务（创建顺序）。
     * <p><b>LRU</b>：淘汰<b>最久未访问</b>的任务（访问顺序）。
     *
     * @return 被淘汰的任务标识；无任务时返回 {@code null}
     */
    private String selectVictimTask() {
        if (eviction == Eviction.FIFO) {
            // FIFO：最早创建的任务先淘汰 ——
            // items 是 LinkedHashMap，迭代序即创建序。
            for (String taskId : items.keySet()) {
                return taskId;
            }
            return null;
        }
        // LRU：最久未访问的任务先淘汰。
        String victim = null;
        long oldest = Long.MAX_VALUE;
        for (String taskId : items.keySet()) {
            Long seen = lastAccess.get(taskId);
            long stamp = seen == null ? 0L : seen;
            if (stamp < oldest) {
                oldest = stamp;
                victim = taskId;
            }
        }
        return victim;
    }
}
