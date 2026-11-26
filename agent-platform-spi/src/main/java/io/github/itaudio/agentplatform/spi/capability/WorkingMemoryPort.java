package io.github.itaudio.agentplatform.spi.capability;

import java.util.List;
import java.util.Optional;

/**
 * 工作记忆端口 —— 任务执行中间态的框架无关读写契约（R-T4-F1）。
 *
 * <p><b>取代 {@code Object} 句柄</b>：工作记忆的框架侧载体是
 * {@code TaskContextState} 与 {@code PlanModeContextState}，
 * 而把框架对象以 {@code Object} 形式返回，等于要求调用方自行强转回框架类型
 * —— 那就<b>直接破坏了适配边界</b>（框架类型经调用方的强转重新进入平台层）。
 * 本端口以纯平台类型表达同一组动作，框架实现隐藏在端口之后。
 *
 * <p><b>作用范围</b>：当前任务（{@code taskId}）的执行中间态。
 * 不同任务互不可见；任务之间不默认召回（F7）。
 *
 * <p><b>默认召回集合</b>：端口维护一个「当前任务上下文」——
 * 显式绑定后，该任务成为默认召回集合的唯一成员；
 * 未绑定时默认召回集合为空，上一任务的内容<b>不被</b>默认召回。
 */
public interface WorkingMemoryPort {

    /**
     * 一条任务项的框架无关投影。
     *
     * @param subject 任务主题
     * @param state   任务状态（如 {@code TODO} / {@code IN_PROGRESS} / {@code DONE}）
     */
    record TaskItem(String subject, String state) {

        /**
         * 规范化构造：主题为空白时拒绝。
         *
         * @throws IllegalArgumentException 主题为空白时抛出
         */
        public TaskItem {
            if (subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("任务主题不能为空");
            }
            state = state == null || state.isBlank() ? "TODO" : state;
        }
    }

    /**
     * 绑定「当前任务上下文」。
     *
     * <p>绑定后该任务成为默认召回集合的唯一成员；
     * 解除绑定后默认召回集合为空。
     *
     * @param taskId 任务标识；不可为空白
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    void bindCurrentTask(String taskId);

    /**
     * 解除「当前任务上下文」绑定。
     *
     * <p>解除后默认召回集合为空 —— 上一任务的内容不再被默认召回。
     */
    void unbindCurrentTask();

    /**
     * 返回当前绑定的任务标识。
     *
     * @return 当前任务标识；未绑定时为 {@code null}
     */
    Optional<String> currentTaskId();

    /**
     * 返回默认召回的任务标识集合。
     *
     * @return 默认召回集合；未绑定当前任务时为空集合
     */
    List<String> defaultRecallTaskIds();

    /**
     * 读取指定任务的任务清单。
     *
     * @param taskId 任务标识；不可为空白
     * @return 任务清单；无内容时为空列表
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    List<TaskItem> tasks(String taskId);

    /**
     * 追加一条任务项到指定任务的任务清单。
     *
     * @param taskId 任务标识；不可为空白
     * @param item   任务项；不可为 {@code null}
     * @throws IllegalArgumentException 任务标识为空白或任务项为 {@code null} 时抛出
     */
    void addTask(String taskId, TaskItem item);

    /**
     * 从指定任务的任务清单中移除一条任务项。
     *
     * @param taskId 任务标识；不可为空白
     * @param subject 任务主题；不可为空白
     * @return 是否确实移除了一条
     * @throws IllegalArgumentException 任务标识或主题为空白时抛出
     */
    boolean removeTask(String taskId, String subject);

    /**
     * 返回指定任务的计划模式是否开启。
     *
     * @param taskId 任务标识；不可为空白
     * @return 计划模式是否开启
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    boolean planModeActive(String taskId);

    /**
     * 设置指定任务的计划模式开关。
     *
     * @param taskId 任务标识；不可为空白
     * @param active 是否开启
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    void setPlanModeActive(String taskId, boolean active);

    /**
     * 读取指定任务的键值中间态。
     *
     * @param taskId 任务标识；不可为空白
     * @param key    键；不可为空白
     * @return 值；不存在时为空
     * @throws IllegalArgumentException 任务标识或键为空白时抛出
     */
    Optional<String> read(String taskId, String key);

    /**
     * 写入指定任务的键值中间态。
     *
     * @param taskId 任务标识；不可为空白
     * @param key    键；不可为空白
     * @param value  值；不可为 {@code null}
     * @throws IllegalArgumentException 任务标识或键为空白、或值为 {@code null} 时抛出
     */
    void write(String taskId, String key, String value);

    /**
     * 清除指定任务的全部中间态。
     *
     * @param taskId 任务标识；不可为空白
     * @throws IllegalArgumentException 任务标识为空白时抛出
     */
    void clearTask(String taskId);
}
