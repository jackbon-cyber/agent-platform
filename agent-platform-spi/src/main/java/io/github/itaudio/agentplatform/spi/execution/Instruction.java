package io.github.itaudio.agentplatform.spi.execution;

import java.time.Duration;
import java.time.Instant;

/**
 * 指令 —— 把用户的一句话变成可跟踪、可校验、可审计的生命周期。
 *
 * <p><b>它是任务状态机的载体</b>：状态迁移必须经 {@link InstructionStateMachine} 校验，
 * 不合法即抛出，绝不静默忽略。
 *
 * <p><b>每次迁移都产生执行事实</b>：{@code lastTransitionBy} 与 {@code lastTransitionReason}
 * 记录「谁触发的、为什么跳」。缺了它们，审计时就是一笔糊涂账。
 *
 * @param instructionId        指令标识
 * @param tenantId             租户标识
 * @param sessionId            所属会话
 * @param goal                 用户原话
 * @param plan                 结构化执行计划（JSON 文本）；未规划时为 {@code null}
 * @param status               当前状态
 * @param planCursor           计划游标：已完成的步骤数
 * @param retryCount           已重试次数
 * @param deadline             截止时刻；无期限时为 {@code null}
 * @param revision             乐观锁版本
 * @param lastTransitionBy     最后一次迁移的触发者
 * @param lastTransitionReason 最后一次迁移的原因
 * @param createdAt            创建时刻
 * @param updatedAt            更新时刻
 * @param compensationForInstructionId 若本指令是补偿指令，则指向被补偿的原指令
 */
public record Instruction(
        String instructionId,
        String tenantId,
        String sessionId,
        String goal,
        String plan,
        InstructionStatus status,
        int planCursor,
        int retryCount,
        Instant deadline,
        long revision,
        String lastTransitionBy,
        String lastTransitionReason,
        Instant createdAt,
        Instant updatedAt,
        String compensationForInstructionId) {

    /**
     * 构造并校验指令。
     *
     * @throws IllegalArgumentException 必填项缺失、游标/重试次数为负、或状态为终态却无迁移原因时抛出
     */
    public Instruction {
        if (instructionId == null || instructionId.isBlank()) {
            throw new IllegalArgumentException("指令标识不能为空");
        }
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("所属会话标识不能为空");
        }
        if (goal == null || goal.isBlank()) {
            throw new IllegalArgumentException("指令目标不能为空");
        }
        if (status == null) {
            throw new IllegalArgumentException("指令状态不能为空");
        }
        if (planCursor < 0) {
            throw new IllegalArgumentException("计划游标不能为负: " + planCursor);
        }
        if (retryCount < 0) {
            throw new IllegalArgumentException("重试次数不能为负: " + retryCount);
        }
        if (revision < 0) {
            throw new IllegalArgumentException("乐观锁版本不能为负: " + revision);
        }
        if (createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("创建时刻与更新时刻不能为空");
        }
        if (status.isTerminal() && (lastTransitionReason == null || lastTransitionReason.isBlank())) {
            throw new IllegalArgumentException(
                    "进入终态必须给出迁移原因，否则审计时无法回答「为什么结束」");
        }
    }

    /**
     * 是否已超过截止时刻。
     *
     * @param now 当前时刻
     * @return 有期限且已过期返回 {@code true}
     */
    public boolean isOverdue(Instant now) {
        return deadline != null && now != null && now.isAfter(deadline);
    }

    /**
     * 剩余时间。
     *
     * @param now 当前时刻
     * @return 剩余时长；无期限时为 {@code null}，已过期则为负值
     */
    public Duration remaining(Instant now) {
        if (deadline == null || now == null) {
            return null;
        }
        return Duration.between(now, deadline);
    }

    /**
     * 迁移到目标状态，产出新指令（版本递增、写入迁移事实）。
     *
     * @param target 目标状态
     * @param by     触发者
     * @param reason 迁移原因
     * @param now    迁移时刻
     * @return 迁移后的指令
     * @throws IllegalStateException 迁移不合法时抛出
     */
    public Instruction transition(
            InstructionStatus target, String by, String reason, Instant now) {
        InstructionStateMachine.requireTransition(status, target);
        if (by == null || by.isBlank()) {
            throw new IllegalArgumentException("迁移必须记录触发者");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("迁移必须记录原因");
        }
        return new Instruction(
                instructionId, tenantId, sessionId, goal, plan, target, planCursor, retryCount,
                deadline, revision + 1, by, reason, createdAt, now, compensationForInstructionId);
    }

    /**
     * 推进计划游标。
     *
     * @param cursor 新的游标值
     * @param now    更新时刻
     * @return 推进后的指令
     * @throws IllegalArgumentException 游标回退或为负时抛出
     */
    public Instruction advanceCursor(int cursor, Instant now) {
        if (cursor < planCursor) {
            throw new IllegalArgumentException(
                    "计划游标不可回退: " + planCursor + " -> " + cursor);
        }
        return new Instruction(
                instructionId, tenantId, sessionId, goal, plan, status, cursor, retryCount,
                deadline, revision + 1, lastTransitionBy, lastTransitionReason,
                createdAt, now, compensationForInstructionId);
    }
}
