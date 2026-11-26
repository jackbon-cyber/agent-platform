package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.PlanModeContextState;
import io.agentscope.core.state.Task;
import io.agentscope.core.state.TaskContextState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * 工作记忆端口的框架实现 —— 把框架的 {@code TaskContextState} /
 * {@code PlanModeContextState} 适配为 SPI 的 {@link WorkingMemoryPort} 契约。
 *
 * <p><b>取代 {@code Object} 句柄</b>（R-T4-F1）：先前版本把框架的任务上下文
 * 以 {@code Object} 返回，要求调用方自行强转 —— 那等于让框架类型经由调用方
 * 重新进入平台层，直接破坏适配边界。本实现把框架类型完全关在内部，
 * 对外只暴露纯平台的读写动作。
 *
 * <p><b>任务维度与框架维度的映射</b>：框架的任务上下文是<b>单份</b>的
 * （{@code AgentState.tasksContext}），而平台侧按 {@code taskId} 隔离。
 * 本实现为每个 {@code taskId} 维护一份框架无关的任务清单投影，
 * 并在当前任务绑定到框架的任务上下文上 ——
 * 框架的任务清单与计划模式开关只在<b>当前任务</b>语境下有意义，
 * 这与框架自身的模型一致。
 *
 * <p><b>默认召回集合</b>（R-T4-F7）：维护一个显式的「当前任务上下文」。
 * 未绑定时默认召回集合为空 —— 上一任务的内容不会被默认召回；
 * 绑定后该任务成为默认召回集合的唯一成员。
 *
 * <p><b>键值中间态的单一数据源</b>：本实现<b>不持有</b>自己的键值存储 ——
 * {@link #read} / {@link #write} / {@link #clearTask} 全部委托给
 * 构造时注入的 {@link TaskMemoryStore}。
 * 能力持有的 store 与端口操作的 store 是<b>同一个实例</b>，
 * 因此同一个 {@code (taskId, key)} 不会在两处存下互相矛盾的值；
 * 能力的 {@code clearTask} 承诺也完整兑现。
 */
final class FrameworkWorkingMemoryPort implements WorkingMemoryPort {

    /** 会话标识 → 框架状态提供者。 */
    private final Function<String, AgentState> stateProvider;

    /** 任务级键值中间态存储 —— 由能力注入，与能力持有的是同一实例。 */
    private final TaskMemoryStore store;

    /** 任务标识 → 该任务的任务清单投影（框架无关）。 */
    private final Map<String, List<TaskItemState>> taskLists = new LinkedHashMap<>();

    /** 任务标识 → 计划模式开关。 */
    private final Map<String, Boolean> planModeFlags = new LinkedHashMap<>();

    /** 当前绑定的任务标识；未绑定时为 {@code null}。 */
    private volatile String currentTaskId;

    /**
     * 构造端口。
     *
     * @param stateProvider 按会话标识解析框架状态；可为 {@code null}（无状态语义）
     * @param store 任务级键值中间态存储；不可为 {@code null}
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    FrameworkWorkingMemoryPort(Function<String, AgentState> stateProvider, TaskMemoryStore store) {
        if (store == null) {
            throw new IllegalArgumentException("任务级记忆存储不能为空");
        }
        this.stateProvider = stateProvider;
        this.store = store;
    }

    @Override
    public synchronized void bindCurrentTask(String taskId) {
        requireTaskId(taskId);
        this.currentTaskId = taskId;
        // 绑定时把该任务的清单投影同步进框架的任务上下文 ——
        // 框架的任务清单只在「当前任务」语境下有意义。
        syncFrameworkTasks(taskId);
    }

    @Override
    public synchronized void unbindCurrentTask() {
        this.currentTaskId = null;
    }

    @Override
    public Optional<String> currentTaskId() {
        return Optional.ofNullable(currentTaskId);
    }

    @Override
    public synchronized List<String> defaultRecallTaskIds() {
        return currentTaskId == null ? List.of() : List.of(currentTaskId);
    }

    @Override
    public synchronized List<TaskItem> tasks(String taskId) {
        requireTaskId(taskId);
        List<TaskItem> result = new ArrayList<>();
        for (TaskItemState state : taskLists.getOrDefault(taskId, List.of())) {
            result.add(new TaskItem(state.subject(), state.state()));
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized void addTask(String taskId, TaskItem item) {
        requireTaskId(taskId);
        if (item == null) {
            throw new IllegalArgumentException("任务项不能为空");
        }
        List<TaskItemState> items =
                taskLists.computeIfAbsent(taskId, key -> new ArrayList<>());
        items.removeIf(existing -> existing.subject().equals(item.subject()));
        items.add(new TaskItemState(item.subject(), item.state()));
        syncFrameworkTasks(taskId);
    }

    @Override
    public synchronized boolean removeTask(String taskId, String subject) {
        requireTaskId(taskId);
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("任务主题不能为空");
        }
        List<TaskItemState> items = taskLists.get(taskId);
        if (items == null) {
            return false;
        }
        boolean removed = items.removeIf(existing -> existing.subject().equals(subject));
        if (removed) {
            syncFrameworkTasks(taskId);
        }
        return removed;
    }

    @Override
    public synchronized boolean planModeActive(String taskId) {
        requireTaskId(taskId);
        Boolean flag = planModeFlags.get(taskId);
        if (flag != null) {
            return flag;
        }
        PlanModeContextState planMode = frameworkPlanModeContext();
        return planMode != null && planMode.isPlanActive();
    }

    @Override
    public synchronized void setPlanModeActive(String taskId, boolean active) {
        requireTaskId(taskId);
        planModeFlags.put(taskId, active);
        PlanModeContextState planMode = frameworkPlanModeContext();
        if (planMode != null) {
            planMode.setPlanActive(active);
        }
    }

    @Override
    public synchronized Optional<String> read(String taskId, String key) {
        requireTaskId(taskId);
        requireKey(key);
        // 键值中间态的单一数据源 —— 与能力持有的 store 是同一实例。
        return store.get(taskId, key);
    }

    @Override
    public synchronized void write(String taskId, String key, String value) {
        requireTaskId(taskId);
        requireKey(key);
        if (value == null) {
            throw new IllegalArgumentException("值不能为空");
        }
        // 键值中间态的单一数据源 —— 与能力持有的 store 是同一实例。
        store.put(taskId, key, value);
    }

    @Override
    public synchronized void clearTask(String taskId) {
        requireTaskId(taskId);
        taskLists.remove(taskId);
        // 键值中间态由共享的 store 承载 —— 清这里即清那里。
        store.clearTask(taskId);
        planModeFlags.remove(taskId);
        if (taskId.equals(currentTaskId)) {
            currentTaskId = null;
        }
    }

    // ---- 框架侧同步 ------------------------------------------------------------------------

    /**
     * 把指定任务的任务清单同步到框架的任务上下文。
     *
     * <p>框架 2.0.4 的 {@code TaskContextState} 暴露 {@code tasksMutable()}，
     * 故这里以「清空后整体替换」的方式同步。
     *
     * @param taskId 任务标识
     */
    private void syncFrameworkTasks(String taskId) {
        if (!taskId.equals(currentTaskId)) {
            // 非当前任务不写入框架上下文 —— 框架的任务上下文只承载当前任务。
            return;
        }
        TaskContextState frameworkTasks = frameworkTasksContext();
        if (frameworkTasks != null) {
            List<Task> mutable = frameworkTasks.tasksMutable();
            mutable.clear();
            mutable.addAll(toFrameworkTasks(taskId));
        }
    }

    /**
     * 把平台侧任务清单投影转换为框架任务列表。
     *
     * @param taskId 任务标识
     * @return 框架任务列表
     */
    private List<Task> toFrameworkTasks(String taskId) {
        List<Task> tasks = new ArrayList<>();
        for (TaskItemState state : taskLists.getOrDefault(taskId, List.of())) {
            tasks.add(
                    Task.builder()
                            .subject(state.subject())
                            .description(state.subject())
                            .state(toFrameworkState(state.state()))
                            .build());
        }
        return tasks;
    }

    /**
     * 把平台侧任务状态解析为框架任务状态。
     *
     * @param state 平台侧状态名
     * @return 框架任务状态
     */
    private static Task.State toFrameworkState(String state) {
        String normalized = state == null ? "" : state.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "IN_PROGRESS", "DOING" -> Task.State.IN_PROGRESS;
            case "COMPLETED", "DONE", "FINISHED" -> Task.State.COMPLETED;
            default -> Task.State.PENDING;
        };
    }

    /**
     * 返回框架的任务上下文。
     *
     * @return 框架任务上下文；不可用时为 {@code null}
     */
    private TaskContextState frameworkTasksContext() {
        AgentState state = resolveState();
        return state == null ? null : state.getTasksContext();
    }

    /**
     * 返回框架的计划模式上下文。
     *
     * @return 框架计划模式上下文；不可用时为 {@code null}
     */
    private PlanModeContextState frameworkPlanModeContext() {
        AgentState state = resolveState();
        return state == null ? null : state.getPlanModeContext();
    }

    /**
     * 解析默认会话的框架状态。
     *
     * @return 框架状态；不可用时为 {@code null}
     */
    private AgentState resolveState() {
        if (stateProvider == null) {
            return null;
        }
        return stateProvider.apply(FrameworkShortTermMemoryPort.DEFAULT_SESSION_ID);
    }

    /**
     * 校验任务标识。
     *
     * @param taskId 任务标识
     */
    private static void requireTaskId(String taskId) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务标识不能为空");
        }
    }

    /**
     * 校验键。
     *
     * @param key 键
     */
    private static void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("键不能为空");
        }
    }

    /** 平台侧任务项的可变投影。 */
    private record TaskItemState(String subject, String state) {
    }
}
