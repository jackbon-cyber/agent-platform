package io.github.itaudio.agentplatform.adapter.execution.memory;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.Instruction;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.store.CheckpointVersionConflictException;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.store.IdempotencyKeyConflictException;
import io.github.itaudio.agentplatform.spi.execution.store.RevisionConflictException;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.store.SessionRevisionConflictException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 内存态执行存储 —— 开发、测试与无数据库部署使用。
 *
 * <p><b>它与数据库实现的语义必须完全一致</b>：版本条件更新、幂等键唯一、
 * 消息只追加、快照版本校验，一条都不能少。
 * 内存实现「宽松一点」是最隐蔽的缺陷来源：
 * 测试全绿，生产才炸。
 *
 * <p><b>它显式声明自己是降级实现</b>：数据在进程退出后丢失，
 * 因此 {@link io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort#degraded()} 返回 {@code true}。
 *
 * <p><b>租户过滤</b>：所有读操作按构造时给定的租户标识过滤，
 * 与既有 {@code InMemoryAgentSessionStore} 的口径一致。
 */
public final class InMemoryExecutionStore implements ExecutionStore {

    /** 当前租户标识。 */
    private final String tenantId;

    /** 会话：会话标识 → 会话。 */
    private final Map<String, AgentSession> sessions = new LinkedHashMap<>();

    /** 指令：指令标识 → 指令。 */
    private final Map<String, Instruction> instructions = new LinkedHashMap<>();

    /** 消息：会话标识 → 消息列表（只追加）。 */
    private final Map<String, List<Message>> messages = new LinkedHashMap<>();

    /** 调用流水：流水标识 → 流水。 */
    private final Map<String, ToolCallRecord> calls = new LinkedHashMap<>();

    /** 幂等键 → 流水标识。 */
    private final Map<String, String> idempotencyIndex = new LinkedHashMap<>();

    /** 快照：会话标识 + 指令标识 → 快照。 */
    private final Map<String, AgentStateSnapshot> snapshots = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantId 当前租户标识
     */
    public InMemoryExecutionStore(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        this.tenantId = tenantId;
    }

    // ---- 会话 -----------------------------------------------------------------------

    @Override
    public synchronized AgentSession createSession(AgentSession session) {
        sessions.put(session.sessionId(), session);
        return session;
    }

    @Override
    public synchronized Optional<AgentSession> findSession(String sessionId) {
        AgentSession session = sessions.get(sessionId);
        if (session == null || !tenantId.equals(session.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(session);
    }

    @Override
    public synchronized AgentSession updateSession(AgentSession session, long expectedRevision) {
        AgentSession existing = sessions.get(session.sessionId());
        if (existing == null || !tenantId.equals(existing.tenantId())) {
            throw new SessionRevisionConflictException(session.sessionId(), expectedRevision, -1L);
        }
        if (existing.revision() != expectedRevision) {
            throw new SessionRevisionConflictException(
                    session.sessionId(), expectedRevision, existing.revision());
        }
        sessions.put(session.sessionId(), session);
        return session;
    }

    // ---- 指令 -----------------------------------------------------------------------

    @Override
    public synchronized Instruction createInstruction(Instruction instruction) {
        instructions.put(instruction.instructionId(), instruction);
        return instruction;
    }

    @Override
    public synchronized Optional<Instruction> findInstruction(String instructionId) {
        Instruction instruction = instructions.get(instructionId);
        if (instruction == null || !tenantId.equals(instruction.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(instruction);
    }

    @Override
    public synchronized Instruction updateInstruction(Instruction instruction, long expectedRevision) {
        Instruction existing = instructions.get(instruction.instructionId());
        if (existing == null || !tenantId.equals(existing.tenantId())) {
            throw new RevisionConflictException(instruction.instructionId(), expectedRevision, -1L);
        }
        if (existing.revision() != expectedRevision) {
            throw new RevisionConflictException(
                    instruction.instructionId(), expectedRevision, existing.revision());
        }
        instructions.put(instruction.instructionId(), instruction);
        return instruction;
    }

    // ---- 消息 -----------------------------------------------------------------------

    @Override
    public synchronized Message appendMessage(Message message) {
        List<Message> stream = messages.computeIfAbsent(message.sessionId(), ignored -> new ArrayList<>());
        boolean duplicated = stream.stream()
                .anyMatch(existing -> existing.sequence() == message.sequence());
        if (duplicated) {
            // 序号是会话内单调递增的标识：重复写入说明调用方在重放同一条事实。
            throw new IllegalArgumentException(
                    "消息序号重复，只追加事实不得被重复写入: " + message.sequence());
        }
        stream.add(message);
        stream.sort(Comparator.comparingLong(Message::sequence));
        return message;
    }

    @Override
    public synchronized List<Message> listMessages(String sessionId, long afterSequence, int limit) {
        List<Message> stream = messages.getOrDefault(sessionId, List.of());
        List<Message> page = new ArrayList<>();
        for (Message message : stream) {
            if (!tenantId.equals(message.tenantId())) {
                continue;
            }
            if (message.sequence() <= afterSequence) {
                continue;
            }
            if (page.size() >= limit) {
                break;
            }
            page.add(message);
        }
        return List.copyOf(page);
    }

    // ---- 调用流水 -------------------------------------------------------------------

    @Override
    public synchronized ToolCallRecord createCall(ToolCallRecord record) {
        String key = record.idempotencyKey();
        if (idempotencyIndex.containsKey(key)) {
            // 唯一约束的等价物：拦截重复登记，而不是产生第二条流水。
            throw new IdempotencyKeyConflictException(key);
        }
        calls.put(record.recordId(), record);
        idempotencyIndex.put(key, record.recordId());
        return record;
    }

    @Override
    public synchronized Optional<ToolCallRecord> findCall(String recordId) {
        ToolCallRecord record = calls.get(recordId);
        if (record == null || !tenantId.equals(record.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(record);
    }

    @Override
    public synchronized Optional<ToolCallRecord> findCallByIdempotencyKey(String idempotencyKey) {
        String recordId = idempotencyIndex.get(idempotencyKey);
        if (recordId == null) {
            return Optional.empty();
        }
        return findCall(recordId);
    }

    @Override
    public synchronized ToolCallRecord updateCall(ToolCallRecord record, long expectedRevision) {
        ToolCallRecord existing = calls.get(record.recordId());
        if (existing == null || !tenantId.equals(existing.tenantId())) {
            throw new RevisionConflictException(record.recordId(), expectedRevision, -1L);
        }
        if (existing.revision() != expectedRevision) {
            throw new RevisionConflictException(
                    record.recordId(), expectedRevision, existing.revision());
        }
        calls.put(record.recordId(), record);
        return record;
    }

    @Override
    public synchronized List<ToolCallRecord> listStaleCalls(Instant now, int limit) {        List<ToolCallRecord> stale = new ArrayList<>();
        for (ToolCallRecord record : calls.values()) {
            if (!tenantId.equals(record.tenantId())) {
                continue;
            }
            if (record.status().isFinal()) {
                continue;
            }
            if (!record.isOverdue(now)) {
                continue;
            }
            if (stale.size() >= limit) {
                break;
            }
            stale.add(record);
        }
        return List.copyOf(stale);
    }

    @Override
    public synchronized List<ToolCallRecord> listCallsNeedingProbe(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        List<ToolCallRecord> needingProbe = new ArrayList<>();
        for (ToolCallRecord record : calls.values()) {
            if (!tenantId.equals(record.tenantId())) {
                continue;
            }
            // 超时与未知都无法断言外部动作是否发生：必须查证。
            if (record.status() != ToolCallStatus.TIMEOUT
                    && record.status() != ToolCallStatus.UNKNOWN) {
                continue;
            }            if (needingProbe.size() >= limit) {
                break;
            }
            needingProbe.add(record);
        }
        needingProbe.sort(Comparator.comparing(ToolCallRecord::updatedAt));
        return List.copyOf(needingProbe);
    }

    // ---- 恢复快照 -------------------------------------------------------------------

    @Override
    public synchronized AgentStateSnapshot saveSnapshot(AgentStateSnapshot snapshot) {
        String key = snapshotKey(snapshot.sessionId(), snapshot.instructionId());
        AgentStateSnapshot existing = snapshots.get(key);
        if (existing != null && snapshot.checkpointVersion() <= existing.checkpointVersion()) {
            // 过期快照不得覆盖更新的状态：等于也不行，同一版本说明是重复提交。
            throw new CheckpointVersionConflictException(
                    snapshot.sessionId(), snapshot.instructionId(),
                    snapshot.checkpointVersion(), existing.checkpointVersion());
        }
        snapshots.put(key, snapshot);
        return snapshot;
    }

    @Override
    public synchronized Optional<AgentStateSnapshot> latestSnapshot(String sessionId, String instructionId) {
        AgentStateSnapshot snapshot = snapshots.get(snapshotKey(sessionId, instructionId));
        if (snapshot == null || !tenantId.equals(snapshot.tenantId())) {
            return Optional.empty();
        }
        return Optional.of(snapshot);
    }

    /**
     * 快照的复合键。
     *
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @return 复合键
     */
    private static String snapshotKey(String sessionId, String instructionId) {
        return sessionId + "|" + instructionId;
    }
}
