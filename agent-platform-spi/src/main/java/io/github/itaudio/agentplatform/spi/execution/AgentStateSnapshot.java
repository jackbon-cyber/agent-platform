package io.github.itaudio.agentplatform.spi.execution;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

/**
 * 恢复快照 —— 让「崩了之后从断点续跑」成为可能的最小结构化数据。
 *
 * <p><b>只存恢复所需</b>：计划游标、业务变量、待处理调用标识、检查点版本。
 * 大段消息原文留在消息表里，检索材料留在各自存储里。
 *
 * <p><b>它不是缓存</b>：必须有明确的持久化事实源与版本策略。
 * 过期快照<b>不得</b>覆盖更新的执行状态 —— 更新以 {@code checkpointVersion} 为条件。
 *
 * <p><b>它不是心智库</b>：不得存放跨会话的用户偏好或情绪判断。
 * 「用户偏好喝茶」属于心智状态，不属于恢复快照 —— 混进来会让快照无限膨胀，
 * 并让「执行视图」与「记忆」两份事实互相污染。
 *
 * @param snapshotId          快照标识
 * @param tenantId            租户标识
 * @param sessionId           所属会话
 * @param instructionId       所属指令
 * @param planCursor          当前执行到计划的第几步
 * @param businessVariables   业务变量（如已查到的订单号）
 * @param pendingCallIds      待处理的工具调用标识
 * @param checkpointVersion   检查点版本，更新必须匹配
 * @param updatedAt           更新时刻
 */
public record AgentStateSnapshot(
        String snapshotId,
        String tenantId,
        String sessionId,
        String instructionId,
        int planCursor,
        Map<String, String> businessVariables,
        Set<String> pendingCallIds,
        long checkpointVersion,
        Instant updatedAt) {

    /**
     * 构造并校验快照。
     *
     * <p>集合与映射被复制为不可变副本：快照一旦写出就不该被外部引用悄悄改动。
     *
     * @throws IllegalArgumentException 必填项缺失、游标或版本为负时抛出
     */
    public AgentStateSnapshot {
        if (snapshotId == null || snapshotId.isBlank()) {
            throw new IllegalArgumentException("快照标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("所属会话标识不能为空");
        }
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("所属指令标识不能为空");
        }
        if (planCursor < 0) {
            throw new IllegalArgumentException("计划游标不能为负: " + planCursor);
        }
        if (checkpointVersion < 0) {
            throw new IllegalArgumentException("检查点版本不能为负: " + checkpointVersion);
        }
        if (updatedAt == null) {
            throw new IllegalArgumentException("更新时刻不能为空");
        }
        businessVariables = businessVariables == null ? Map.of() : Map.copyOf(businessVariables);
        pendingCallIds = pendingCallIds == null ? Set.of() : Set.copyOf(pendingCallIds);
    }

    /**
     * 推进到下一个检查点版本。
     *
     * @param cursor 新的计划游标
     * @param vars   新的业务变量
     * @param pending 新的待处理调用
     * @param now    更新时刻
     * @return 新版本快照
     * @throws IllegalArgumentException 游标回退时抛出
     */
    public AgentStateSnapshot advance(
            int cursor, Map<String, String> vars, Set<String> pending, Instant now) {
        if (cursor < planCursor) {
            throw new IllegalArgumentException("计划游标不可回退: " + planCursor + " -> " + cursor);
        }
        return new AgentStateSnapshot(
                snapshotId, tenantId, sessionId, instructionId, cursor, vars, pending,
                checkpointVersion + 1, now);
    }
}
