package io.github.itaudio.agentplatform.core.capability.loop;

import io.github.itaudio.agentplatform.spi.loop.EvidenceBundle;
import io.github.itaudio.agentplatform.spi.loop.LoopRole;
import io.github.itaudio.agentplatform.spi.loop.LoopState;
import io.github.itaudio.agentplatform.spi.loop.LoopStateRecord;
import io.github.itaudio.agentplatform.spi.loop.LoopTaskTablePort;
import io.github.itaudio.agentplatform.spi.loop.VersionBinding;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 闭环任务表服务 —— 编排三道守卫，把状态流转的唯一入口收敛到一处。
 *
 * <p><b>为什么守卫与写入要分开</b>：
 * 「全部守卫通过后才写入」是「被拒绝的流转不产生任何状态记录」的实现方式。
 * 若守卫与写入混在同一个方法里，异常一旦在中途抛出，
 * 就可能留下「写了一半」的状态。
 *
 * <p><b>三道守卫的顺序不可交换</b>：
 * ① 推进权 —— 先判「谁有资格」；
 * ② 证据准入 —— 不同状态要的证据不同；
 * ③ 版本一致性 —— 只在复验路径有意义，且依赖②已确认状态合法。
 *
 * <p><b>为什么按任务项加锁</b>：
 * 同一任务项被两个角色同时推进时，若都通过守卫，就会追加两条状态记录 ——
 * 状态轨迹出现分叉，闭环的「当前状态」不再唯一。
 * 加锁让并发推进退化为「一条成功、另一条得到可定位的冲突错误」。
 */
public final class LoopTaskTableService {

    /**
     * 任务表端口。
     */
    private final LoopTaskTablePort taskTable;

    /**
     * 推进权守卫。
     */
    private final StateTransitionGuard transitionGuard;

    /**
     * 证据准入守卫。
     */
    private final EvidenceAdmissionGuard evidenceGuard;

    /**
     * 版本一致性守卫。
     */
    private final VersionConsistencyGuard versionGuard;

    /**
     * 记录标识生成器 —— 保证同一任务项内的记录标识不重复。
     */
    private final java.util.function.Supplier<String> recordIdSupplier;

    /**
     * 任务项级锁 —— 同一任务项的推进串行化，不同任务项互不阻塞。
     */
    private final Map<String, ReentrantLock> taskLocks = new ConcurrentHashMap<>();

    /**
     * 以默认依赖构造服务。
     *
     * @param taskTable 任务表端口；不可为 {@code null}
     */
    public LoopTaskTableService(LoopTaskTablePort taskTable) {
        this(taskTable, new StateTransitionGuard(), new EvidenceAdmissionGuard(),
                new VersionConsistencyGuard(), LoopTaskTableService::generateRecordId);
    }

    /**
     * 以全部依赖构造服务。
     *
     * @param taskTable         任务表端口；不可为 {@code null}
     * @param transitionGuard   推进权守卫；不可为 {@code null}
     * @param evidenceGuard     证据准入守卫；不可为 {@code null}
     * @param versionGuard      版本一致性守卫；不可为 {@code null}
     * @param recordIdSupplier  记录标识生成器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LoopTaskTableService(LoopTaskTablePort taskTable,
                                StateTransitionGuard transitionGuard,
                                EvidenceAdmissionGuard evidenceGuard,
                                VersionConsistencyGuard versionGuard,
                                java.util.function.Supplier<String> recordIdSupplier) {
        if (taskTable == null) {
            throw new IllegalArgumentException("任务表端口不能为空");
        }
        if (transitionGuard == null) {
            throw new IllegalArgumentException("推进权守卫不能为空");
        }
        if (evidenceGuard == null) {
            throw new IllegalArgumentException("证据准入守卫不能为空");
        }
        if (versionGuard == null) {
            throw new IllegalArgumentException("版本一致性守卫不能为空");
        }
        if (recordIdSupplier == null) {
            throw new IllegalArgumentException("记录标识生成器不能为空");
        }
        this.taskTable = taskTable;
        this.transitionGuard = transitionGuard;
        this.evidenceGuard = evidenceGuard;
        this.versionGuard = versionGuard;
        this.recordIdSupplier = recordIdSupplier;
    }

    /**
     * 生成记录标识。
     *
     * <p>用 UUID 而非自增序列：记录标识只需唯一，不需要连续，
     * 而 UUID 让多实例写入同一张表时不必协调序列。
     *
     * @return 记录标识
     */
    private static String generateRecordId() {
        return "rec-" + java.util.UUID.randomUUID();
    }

    /**
     * 推进任务项到目标状态。
     *
     * <p>这是状态流转的唯一入口 —— 所有写入都必须经过本方法，
     * 否则就绕过了三道守卫。
     *
     * @param taskId         任务项标识；不可为空白
     * @param role           发起推进的角色；不可为 {@code null}
     * @param target         目标状态；不可为 {@code null}
     * @param evidence       证据包；不可为 {@code null}
     * @param versionBinding 版本绑定；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法或证据不满足准入时抛出
     * @throws IllegalStateException 推进权不足、状态序列非法、版本不一致或并发推进冲突时抛出
     * @throws LoopTaskTablePort.LoopTaskTableException 持久化失败时抛出
     */
    public void advance(String taskId, LoopRole role, LoopState target,
                        EvidenceBundle evidence, VersionBinding versionBinding) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        ReentrantLock lock = taskLocks.computeIfAbsent(taskId, key -> new ReentrantLock());
        lock.lock();
        try {
            LoopStateRecord record = new LoopStateRecord(
                    recordIdSupplier.get(), taskId.trim(), target, role,
                    evidence, versionBinding, Instant.now());
            adjudicate(taskId.trim(), record);
            taskTable.appendStateRecord(taskId.trim(), record);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 裁决一次状态流转 —— 四道守卫依次执行。
     *
     * <p><b>为什么四道而不是三道</b>：
     * 「谁有资格推进」与「从哪能推到哪」是两个不同的问题。
     * 推进权矩阵回答前者，状态序列合法性回答后者 ——
     * 少了后者，{@code FIND → TODO} 可以被连续执行两次，
     * 任务项会出现两条 todo 记录，轨迹分叉。
     *
     * <p><b>顺序不可交换</b>：
     * ① 推进权 —— 先判「谁有资格」；
     * ② 状态序列 —— 再判「这个流转本身合法吗」；
     * ③ 证据准入 —— 不同状态要的证据不同；
     * ④ 版本一致性 —— 只在复验路径有意义，且依赖③已确认状态合法。
     *
     * @param taskId  任务项标识；不可为空白
     * @param record  待追加的状态记录；不可为 {@code null}
     * @throws IllegalArgumentException 证据不满足准入时抛出
     * @throws IllegalStateException 推进权不足、状态序列非法或版本不一致时抛出
     */
    public void adjudicate(String taskId, LoopStateRecord record) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("任务项标识不能为空");
        }
        if (record == null) {
            throw new IllegalArgumentException("状态记录不能为空");
        }
        // 守卫一：谁有资格推进
        transitionGuard.checkAdvanceRight(record.role(), record.state());
        // 守卫二：这个状态序列本身合法吗
        checkStateSequence(taskId, record.state());
        // 守卫三：证据齐不齐且对不对
        evidenceGuard.checkAdmission(record.state(), record.evidence());
        // 守卫四：版本对不对（仅复验路径）
        if (record.state() == LoopState.RESOLVE || record.state() == LoopState.REOPEN) {
            versionGuard.checkForVerify(record);
        }
    }

    /**
     * 校验状态序列合法性 —— 目标任务项的当前状态能否进入目标状态。
     *
     * <p><b>为什么这条守卫让并发推进自然收敛为「一条成功」</b>：
     * 第一个执行者把任务项推进到 todo 后，
     * 第二个执行者读到的当前状态已是 todo，
     * 而 todo 的合法后继不含 todo —— 于是被拒绝。
     * 「只有一条成功」因此来自状态模型本身，而不是额外的并发计数。
     *
     * @param taskId 任务项标识
     * @param target 目标状态
     * @throws IllegalStateException 序列非法时抛出
     */
    private void checkStateSequence(String taskId, LoopState target) {
        LoopStateRecord current = taskTable.currentState(taskId);
        if (current == null) {
            // 任务项尚无任何记录 —— 只能由 FIND 线首次发现
            if (target != LoopState.TODO) {
                throw new IllegalStateException(
                        "任务项 " + taskId + " 尚无状态记录，只能首次进入 todo，"
                                + "不能直接进入 " + target.id());
            }
            return;
        }
        LoopState from = current.state();
        if (io.github.itaudio.agentplatform.spi.loop.LoopStateMachine
                .canTransition(from, target)) {
            return;
        }
        throw new IllegalStateException(
                "任务项 " + taskId + " 的状态序列非法：不能从 " + from.id()
                        + " 进入 " + target.id() + "；该状态的合法后继为 "
                        + describeSuccessors(from));
    }

    /**
     * 把合法后继集合渲染成可读文本。
     *
     * @param from 当前状态
     * @return 可读描述；终态时说明已是终态
     */
    private static String describeSuccessors(LoopState from) {
        java.util.Set<LoopState> successors =
                io.github.itaudio.agentplatform.spi.loop.LoopStateMachine
                        .allowedSuccessors(from);
        if (successors.isEmpty()) {
            return "（无 —— " + from.id() + " 是终态）";
        }
        StringBuilder builder = new StringBuilder();
        for (LoopState state : successors) {
            if (builder.length() > 0) {
                builder.append(", ");
            }
            builder.append(state.id());
        }
        return builder.toString();
    }

    /**
     * 读取任务项的完整状态轨迹。
     *
     * @param taskId 任务项标识；不可为空白
     * @return 状态记录列表，按发生时间升序
     * @throws LoopTaskTablePort.LoopTaskTableException 读取失败时抛出
     */
    public java.util.List<LoopStateRecord> trajectory(String taskId) {
        return taskTable.trajectory(taskId);
    }

    /**
     * 读取任务项的当前状态。
     *
     * @param taskId 任务项标识；不可为空白
     * @return 当前状态记录；无记录时返回 {@code null}
     * @throws LoopTaskTablePort.LoopTaskTableException 读取失败时抛出
     */
    public LoopStateRecord currentState(String taskId) {
        return taskTable.currentState(taskId);
    }

    /**
     * 按状态与推进角色查询待处理的任务项。
     *
     * <p>这是<b>消息丢失后的恢复机制</b> —— 消息只作通知，
     * 真正的待办清单始终从任务表读。
     *
     * @param state 状态；可为 {@code null} 表示不限
     * @param role  推进角色；可为 {@code null} 表示不限
     * @return 任务项标识列表
     * @throws LoopTaskTablePort.LoopTaskTableException 查询失败时抛出
     */
    public java.util.List<String> findPending(LoopState state, LoopRole role) {
        return taskTable.findTasks(state, role);
    }

    /**
     * 记录任务项的版本绑定。
     *
     * @param taskId  任务项标识；不可为空白
     * @param binding 版本绑定；不可为 {@code null}
     * @throws LoopTaskTablePort.LoopTaskTableException 写入失败时抛出
     */
    public void bindVersion(String taskId, VersionBinding binding) {
        taskTable.bindVersion(taskId, binding);
    }
}
