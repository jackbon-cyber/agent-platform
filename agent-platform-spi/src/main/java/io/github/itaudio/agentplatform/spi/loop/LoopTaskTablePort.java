package io.github.itaudio.agentplatform.spi.loop;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import java.util.List;

/**
 * 闭环任务表端口 —— 闭环的唯一交接介质。
 *
 * <p><b>为什么任务表是唯一交接介质</b>：
 * 没有唯一交接介质时，多 Agent 会各自探索、各自判断、各自推进状态，
 * 最终得到互相矛盾的状态和无法追溯的结论 ——
 * 比人工协作更糟，因为人工协作至少有人可以对质。
 *
 * <p><b>状态变化只能通过追加发生</b>：
 * 本契约<b>不提供</b>更新或删除状态记录的接口。
 * 「当前状态」是「最新一条记录」这一派生概念，而不是被存储的字段。
 * 这样「首次失败记录永不被覆盖」就不是一条约定，而是数据模型本身的性质。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface LoopTaskTablePort extends CapabilityAware {

    /** 端口标识 —— 闭环任务表的可插拔边界标识。 */
    String PORT_ID = "loop.task.table";

    /**
     * 追加一条状态记录 —— 任务项的状态变化只能通过本方法发生。
     *
     * @param taskId 任务项标识；不可为空白
     * @param record 待追加的状态记录；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws LoopTaskTableException 追加失败时抛出（错误须可定位）
     */
    void appendStateRecord(String taskId, LoopStateRecord record);

    /**
     * 读取任务项的完整状态轨迹。
     *
     * @param taskId 任务项标识；不可为空白
     * @return 状态记录列表，按发生时间升序；无记录时返回空列表
     * @throws IllegalArgumentException 任务项标识为空白时抛出
     * @throws LoopTaskTableException 读取失败时抛出（错误须可定位）
     */
    List<LoopStateRecord> trajectory(String taskId);

    /**
     * 读取任务项的当前状态 —— 即最新一条状态记录。
     *
     * @param taskId 任务项标识；不可为空白
     * @return 当前状态记录；无记录时返回 {@code null}
     * @throws IllegalArgumentException 任务项标识为空白时抛出
     * @throws LoopTaskTableException 读取失败时抛出（错误须可定位）
     */
    LoopStateRecord currentState(String taskId);

    /**
     * 按状态与推进角色查询任务项。
     *
     * <p>参数为 {@code null} 表示该维度不限。
     *
     * @param state 状态；可为 {@code null} 表示不限状态
     * @param role  推进角色；可为 {@code null} 表示不限角色
     * @return 任务项标识列表；无匹配时返回空列表
     * @throws LoopTaskTableException 查询失败时抛出（错误须可定位）
     */
    List<String> findTasks(LoopState state, LoopRole role);

    /**
     * 记录任务项的版本绑定。
     *
     * <p><b>为什么版本绑定单独成方法而不塞进状态记录</b>：
     * 版本信息是逐步补齐的 —— 先有目标构建，部署后才有部署构建，
     * 复验时才有复验环境。而状态记录是<b>追加</b>的，
     * 不能事后补字段。两者生命周期不同，因此分开。
     *
     * @param taskId  任务项标识；不可为空白
     * @param binding 版本绑定；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws LoopTaskTableException 写入失败时抛出（错误须可定位）
     */
    void bindVersion(String taskId, VersionBinding binding);

    /**
     * 读取任务项当前的版本绑定。
     *
     * @param taskId 任务项标识；不可为空白
     * @return 版本绑定；尚未绑定时返回 {@code null}
     * @throws IllegalArgumentException 任务项标识为空白时抛出
     * @throws LoopTaskTableException 读取失败时抛出（错误须可定位）
     */
    VersionBinding versionBinding(String taskId);

    /**
     * 任务表的失败异常。
     *
     * <p>只携带字符串信息，零技术栈类型 ——
     * 若携带 JDBC 或 HTTP 的异常类型，调用方就得靠猜异常类型来判断
     * 「哪些错误可以降级、哪些是致命」。
     */
    class LoopTaskTableException extends RuntimeException {

        /**
         * 以消息构造。
         *
         * @param message 错误消息；须可定位（指明任务项、操作与原因）
         */
        public LoopTaskTableException(String message) {
            super(message);
        }

        /**
         * 以消息与原因构造。
         *
         * @param message 错误消息；须可定位
         * @param cause   原因
         */
        public LoopTaskTableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
