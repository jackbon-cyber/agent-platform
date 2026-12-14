package io.github.itaudio.agentplatform.adapter.execution;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.execution.Instruction;
import io.github.itaudio.agentplatform.spi.execution.InstructionStateMachine;
import io.github.itaudio.agentplatform.spi.execution.InstructionStatus;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.MessageKind;
import io.github.itaudio.agentplatform.spi.execution.MessageSenderType;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.store.IdempotencyKeyConflictException;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 执行单元的<b>共享编排</b>：用例顺序与领域规则判定只写一次。
 *
 * <p><b>为什么要有这一层</b>：内存实现与数据库实现若各写一份编排，
 * 二者的差异就会藏在「谁多校验了一步」这种细节里 ——
 * 测试用内存实现全绿，生产用数据库实现才炸。
 * 把编排收敛到一处，两种实现只在<b>存储</b>上不同，
 * 而存储的语义由同一组契约测试约束。
 *
 * <p>子类只负责：给出存储实现、声明是否降级、给出实现标识。
 */
public abstract class AbstractExecutionUnit implements ExecutionUnitPort {

    /** 存储实现。 */
    private final ExecutionStore store;

    /**
     * 构造执行单元。
     *
     * @param store 存储实现；不可为 {@code null}
     * @throws IllegalArgumentException 存储为空时抛出
     */
    protected AbstractExecutionUnit(ExecutionStore store) {
        if (store == null) {
            throw new IllegalArgumentException("存储实现不能为空");
        }
        this.store = store;
    }

    @Override
    public ExecutionStore store() {
        return store;
    }

    @Override
    public AgentSession start(StartCommand command) {
        Optional<AgentSession> existing = store.findSession(command.sessionId());
        if (existing.isPresent()) {
            if (existing.get().isTerminal()) {
                // 终态不可逆：拒绝新增指令，而不是悄悄复活会话。
                throw new IllegalStateException(
                        "会话已处于终态 " + existing.get().state() + "，拒绝新增指令");
            }
            throw new IllegalStateException("会话已存在: " + command.sessionId());
        }
        AgentSession session = store.createSession(new AgentSession(
                command.tenantId(), command.sessionId(), command.agentName(),
                command.agentVersion(), command.userId(), SessionState.ACTIVE,
                command.now(), null, AgentSession.INITIAL_REVISION));
        store.createInstruction(new Instruction(
                command.instructionId(), command.tenantId(), command.sessionId(), command.goal(),
                null, InstructionStatus.PLANNING, 0, 0, null, 0L, command.userId(),
                "执行已开启", command.now(), command.now(), null));
        store.appendMessage(new Message(
                "msg-" + command.sessionId() + "-1", command.tenantId(), command.sessionId(),
                command.instructionId(), 1L, MessageSenderType.USER, MessageKind.TEXT,
                "{\"text\":" + quote(command.goal()) + "}", command.now()));
        return session;
    }

    @Override
    public Instruction advance(
            String instructionId, InstructionStatus target, String by, String reason, Instant now) {
        Instruction current = store.findInstruction(instructionId)
                .orElseThrow(() -> new IllegalStateException("指令不存在: " + instructionId));
        // 合法性由状态机判定，不合法直接抛出（绝不静默忽略）。
        Instruction moved = current.transition(target, by, reason, now);
        return store.updateInstruction(moved, current.revision());
    }

    @Override
    public ToolCallRecord registerCall(RegisterCallCommand command) {
        Optional<ToolCallRecord> existing = store.findCallByIdempotencyKey(command.idempotencyKey());
        if (existing.isPresent()) {
            // 防重的落点：同一逻辑步骤不产生第二条流水。
            return existing.get();
        }
        ToolCallRecord record = new ToolCallRecord(
                command.recordId(), command.tenantId(), command.sessionId(),
                command.instructionId(), command.stepId(), command.toolId(), 1,
                command.inputArgs(), null, ToolCallStatus.RUNNING, command.deadlineAt(),
                0L, command.now(), command.now());
        try {
            return store.createCall(record);
        } catch (IdempotencyKeyConflictException conflict) {
            // 并发窗口：另一写者刚插入，取回它的记录而不是报错。
            return store.findCallByIdempotencyKey(conflict.idempotencyKey())
                    .orElseThrow(() -> conflict);
        }
    }

    @Override
    public ToolCallRecord completeCall(
            String recordId, ToolCallStatus status, String output, Instant now) {
        ToolCallRecord current = store.findCall(recordId)
                .orElseThrow(() -> new IllegalStateException("调用流水不存在: " + recordId));
        // 终态记录不得改写：迟到的结果只能追加审计事实（由调用方另行处理）。
        ToolCallRecord completed = current.complete(status, output, now);
        return store.updateCall(completed, current.revision());
    }

    @Override
    public AgentStateSnapshot saveSnapshot(AgentStateSnapshot snapshot) {
        return store.saveSnapshot(snapshot);
    }

    @Override
    public Optional<AgentStateSnapshot> latestSnapshot(String sessionId, String instructionId) {
        return store.latestSnapshot(sessionId, instructionId);
    }

    @Override
    public List<Message> messages(String sessionId, long afterSequence, int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("分页上限必须为正: " + limit);
        }
        return store.listMessages(sessionId, afterSequence, limit);
    }

    @Override
    public AgentSession finish(String sessionId, SessionState target, Instant now) {
        if (target == null || !target.isTerminal()) {
            throw new IllegalStateException("收束目标必须是终态: " + target);
        }
        AgentSession current = store.findSession(sessionId)
                .orElseThrow(() -> new IllegalStateException("会话不存在: " + sessionId));
        AgentSession finished = current.withState(target, now);
        return store.updateSession(finished, current.revision());
    }

    /**
     * 校验迁移是否合法（供调用方在提交前预判）。
     *
     * @param from 当前状态
     * @param to   目标状态
     * @return 合法返回 {@code true}
     */
    public static boolean canAdvance(InstructionStatus from, InstructionStatus to) {
        return InstructionStateMachine.canTransition(from, to);
    }

    /**
     * 把文本转成 JSON 字符串字面量（最小转义，不引入 JSON 库）。
     *
     * @param text 原文
     * @return JSON 字符串
     */
    protected static String quote(String text) {
        StringBuilder builder = new StringBuilder("\"");
        for (char ch : text.toCharArray()) {
            switch (ch) {
                case '"' -> builder.append("\\\"");
                case '\\' -> builder.append("\\\\");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                default -> builder.append(ch);
            }
        }
        return builder.append('"').toString();
    }
}
