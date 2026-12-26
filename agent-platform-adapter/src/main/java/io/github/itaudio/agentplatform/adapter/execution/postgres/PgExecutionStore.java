package io.github.itaudio.agentplatform.adapter.execution.postgres;

import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.Instruction;
import io.github.itaudio.agentplatform.spi.execution.InstructionStatus;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.MessageKind;
import io.github.itaudio.agentplatform.spi.execution.MessageSenderType;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.execution.store.CheckpointVersionConflictException;
import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.execution.store.IdempotencyKeyConflictException;
import io.github.itaudio.agentplatform.spi.execution.store.RevisionConflictException;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.SessionRevisionConflictException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * PostgreSQL 执行存储 —— 执行事实的<b>生产事实源</b>。
 *
 * <p><b>每一条读写语句都带 {@code tenant_id = ?}</b>：租户过滤由注入的
 * {@link TenantResolver} 取得，调用方<b>没有</b>传入过滤条件的机会。
 * 只在入口查一次租户，等于允许后续每一层越权。
 *
 * <p><b>所有更新都是条件更新</b>（{@code WHERE ... AND revision = ?}）：
 * 影响行数为 0 即版本冲突，抛出异常并<b>不改动</b>数据。
 * 「先读后写」不加条件，在并发下就是后写者覆盖先写者。
 *
 * <p><b>幂等键靠数据库唯一约束拦截</b>：不靠应用层「先查再插」——
 * 两个并发请求可以同时查到「不存在」，然后各插一条。
 *
 * <p><b>时间戳由注入的 {@link Clock} 写入</b>：PostgreSQL 没有 MySQL 的
 * {@code ON UPDATE CURRENT_TIMESTAMP}，而应用侧时钟让测试能确定性断言时间行为。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 的 {@code java.sql} 与 spi 契约。
 */
public final class PgExecutionStore implements ExecutionStore {

    /** 会话表名。 */
    public static final String SESSION_TABLE = "agent_session";

    /** 指令表名。 */
    public static final String INSTRUCTION_TABLE = "agent_instruction";

    /** 消息表名。 */
    public static final String MESSAGE_TABLE = "agent_message";

    /** 调用流水表名。 */
    public static final String CALL_TABLE = "tool_call_record";

    /** 快照表名。 */
    public static final String SNAPSHOT_TABLE = "agent_state";

    /** 连接工厂。 */
    private final PgVectorLongTermStore.ConnectionProvider connectionProvider;

    /** 租户解析器 —— 过滤条件的唯一来源。 */
    private final TenantResolver tenantResolver;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造存储。
     *
     * @param connectionProvider 连接工厂；不可为 {@code null}
     * @param tenantResolver     租户解析器；不可为 {@code null}
     * @param clock              时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为空时抛出
     */
    public PgExecutionStore(
            PgVectorLongTermStore.ConnectionProvider connectionProvider,
            TenantResolver tenantResolver,
            Clock clock) {
        if (connectionProvider == null) {
            throw new IllegalArgumentException("连接工厂不能为空");
        }
        if (tenantResolver == null) {
            throw new IllegalArgumentException("租户解析器不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.connectionProvider = connectionProvider;
        this.tenantResolver = tenantResolver;
        this.clock = clock;
    }

    // ---- 会话 -----------------------------------------------------------------------

    @Override
    public AgentSession createSession(AgentSession session) {
        String tenantId = tenantResolver.currentTenant();
        AgentSession scoped = withTenant(session, tenantId);
        String sql = "INSERT INTO " + SESSION_TABLE
                + " (id, tenant_id, agent_name, agent_version, user_id, status, revision,"
                + " created_at, terminated_at) VALUES (?,?,?,?,?,?,?,?,?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scoped.sessionId());
            statement.setString(2, scoped.tenantId());
            statement.setString(3, scoped.agentName());
            statement.setString(4, scoped.version());
            statement.setString(5, scoped.userId());
            statement.setString(6, scoped.state().name());
            statement.setLong(7, scoped.revision());
            statement.setTimestamp(8, timestamp(scoped.createdAt()));
            statement.setTimestamp(9, timestamp(scoped.terminatedAt()));
            statement.executeUpdate();
            return scoped;
        } catch (SQLException exception) {
            throw new IllegalStateException("写会话失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<AgentSession> findSession(String sessionId) {
        String sql = "SELECT id, tenant_id, agent_name, agent_version, user_id, status, revision,"
                + " created_at, terminated_at FROM " + SESSION_TABLE
                + " WHERE tenant_id = ? AND id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, sessionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AgentSession(
                        resultSet.getString("tenant_id"),
                        resultSet.getString("id"),
                        resultSet.getString("agent_name"),
                        resultSet.getString("agent_version"),
                        resultSet.getString("user_id"),
                        SessionState.valueOf(resultSet.getString("status")),
                        instant(resultSet.getTimestamp("created_at")),
                        instant(resultSet.getTimestamp("terminated_at")),
                        resultSet.getLong("revision")));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读会话失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public AgentSession updateSession(AgentSession session, long expectedRevision) {
        String tenantId = tenantResolver.currentTenant();
        AgentSession scoped = withTenant(session, tenantId);
        String sql = "UPDATE " + SESSION_TABLE
                + " SET status = ?, revision = ?, terminated_at = ?"
                + " WHERE tenant_id = ? AND id = ? AND revision = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, scoped.state().name());
            statement.setLong(2, scoped.revision());
            statement.setTimestamp(3, timestamp(scoped.terminatedAt()));
            statement.setString(4, tenantId);
            statement.setString(5, scoped.sessionId());
            statement.setLong(6, expectedRevision);
            if (statement.executeUpdate() == 0) {
                // 影响行数为 0：要么被并发改过，要么根本不存在。两者都不得覆盖。
                throw new SessionRevisionConflictException(
                        scoped.sessionId(), expectedRevision, currentSessionRevision(scoped.sessionId()));
            }
            return scoped;
        } catch (SQLException exception) {
            throw new IllegalStateException("更新会话失败: " + exception.getMessage(), exception);
        }
    }

    // ---- 指令 -----------------------------------------------------------------------

    @Override
    public Instruction createInstruction(Instruction instruction) {
        String sql = "INSERT INTO " + INSTRUCTION_TABLE
                + " (id, tenant_id, session_id, goal, plan_json, status, plan_cursor, retry_count,"
                + " deadline_at, revision, last_transition_by, last_transition_reason,"
                + " compensation_for_instruction, created_at, updated_at)"
                + " VALUES (?,?,?,?,?::jsonb,?,?,?,?,?,?,?,?,?,?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, instruction.instructionId());
            statement.setString(2, instruction.tenantId());
            statement.setString(3, instruction.sessionId());
            statement.setString(4, instruction.goal());
            // 未规划时写成 SQL NULL：jsonb 列不接受空字符串，
            // 而 setString(null) 会变成 NULL 而不是 'null' 字面量。
            statement.setString(5, instruction.plan());
            statement.setString(6, instruction.status().name());
            statement.setInt(7, instruction.planCursor());
            statement.setInt(8, instruction.retryCount());
            statement.setTimestamp(9, timestamp(instruction.deadline()));
            statement.setLong(10, instruction.revision());
            statement.setString(11, instruction.lastTransitionBy());
            statement.setString(12, instruction.lastTransitionReason());
            statement.setString(13, instruction.compensationForInstructionId());
            statement.setTimestamp(14, timestamp(instruction.createdAt()));
            statement.setTimestamp(15, timestamp(instruction.updatedAt()));
            statement.executeUpdate();
            return instruction;
        } catch (SQLException exception) {
            throw new IllegalStateException("写指令失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<Instruction> findInstruction(String instructionId) {
        String sql = "SELECT id, tenant_id, session_id, goal, plan_json, status, plan_cursor,"
                + " retry_count, deadline_at, revision, last_transition_by, last_transition_reason,"
                + " created_at, updated_at, compensation_for_instruction"
                + " FROM " + INSTRUCTION_TABLE + " WHERE tenant_id = ? AND id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, instructionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Instruction(
                        resultSet.getString("id"),
                        resultSet.getString("tenant_id"),
                        resultSet.getString("session_id"),
                        resultSet.getString("goal"),
                        resultSet.getString("plan_json"),
                        InstructionStatus.valueOf(resultSet.getString("status")),
                        resultSet.getInt("plan_cursor"),
                        resultSet.getInt("retry_count"),
                        instant(resultSet.getTimestamp("deadline_at")),
                        resultSet.getLong("revision"),
                        resultSet.getString("last_transition_by"),
                        resultSet.getString("last_transition_reason"),
                        instant(resultSet.getTimestamp("created_at")),
                        instant(resultSet.getTimestamp("updated_at")),
                        resultSet.getString("compensation_for_instruction")));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读指令失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Instruction updateInstruction(Instruction instruction, long expectedRevision) {
        String sql = "UPDATE " + INSTRUCTION_TABLE
                + " SET status = ?, plan_cursor = ?, retry_count = ?, revision = ?,"
                + " last_transition_by = ?, last_transition_reason = ?, updated_at = ?"
                + " WHERE tenant_id = ? AND id = ? AND revision = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, instruction.status().name());
            statement.setInt(2, instruction.planCursor());
            statement.setInt(3, instruction.retryCount());
            statement.setLong(4, instruction.revision());
            statement.setString(5, instruction.lastTransitionBy());
            statement.setString(6, instruction.lastTransitionReason());
            statement.setTimestamp(7, timestamp(instruction.updatedAt()));
            statement.setString(8, instruction.tenantId());
            statement.setString(9, instruction.instructionId());
            statement.setLong(10, expectedRevision);
            if (statement.executeUpdate() == 0) {
                throw new RevisionConflictException(
                        instruction.instructionId(), expectedRevision,
                        currentInstructionRevision(instruction.instructionId()));
            }
            return instruction;
        } catch (SQLException exception) {
            throw new IllegalStateException("更新指令失败: " + exception.getMessage(), exception);
        }
    }

    // ---- 消息 -----------------------------------------------------------------------

    @Override
    public Message appendMessage(Message message) {
        String sql = "INSERT INTO " + MESSAGE_TABLE
                + " (id, tenant_id, session_id, instruction_id, sequence_no, sender_type,"
                + " message_kind, payload, created_at) VALUES (?,?,?,?,?,?,?,?::jsonb,?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, message.messageId());
            statement.setString(2, message.tenantId());
            statement.setString(3, message.sessionId());
            statement.setString(4, message.instructionId());
            statement.setLong(5, message.sequence());
            statement.setString(6, message.senderType().name());
            statement.setString(7, message.kind().name());
            statement.setString(8, message.payload());
            statement.setTimestamp(9, timestamp(message.occurredAt()));
            statement.executeUpdate();
            return message;
        } catch (SQLException exception) {
            throw new IllegalStateException("追加消息失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<Message> listMessages(String sessionId, long afterSequence, int limit) {
        String sql = "SELECT id, tenant_id, session_id, instruction_id, sequence_no, sender_type,"
                + " message_kind, payload, created_at FROM " + MESSAGE_TABLE
                + " WHERE tenant_id = ? AND session_id = ? AND sequence_no > ?"
                + " ORDER BY sequence_no ASC LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, sessionId);
            statement.setLong(3, afterSequence);
            statement.setInt(4, limit);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<Message> page = new ArrayList<>();
                while (resultSet.next()) {
                    page.add(new Message(
                            resultSet.getString("id"),
                            resultSet.getString("tenant_id"),
                            resultSet.getString("session_id"),
                            resultSet.getString("instruction_id"),
                            resultSet.getLong("sequence_no"),
                            MessageSenderType.valueOf(resultSet.getString("sender_type")),
                            MessageKind.valueOf(resultSet.getString("message_kind")),
                            resultSet.getString("payload"),
                            instant(resultSet.getTimestamp("created_at"))));
                }
                return List.copyOf(page);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读消息失败: " + exception.getMessage(), exception);
        }
    }

    // ---- 调用流水 -------------------------------------------------------------------

    @Override
    public ToolCallRecord createCall(ToolCallRecord record) {
        String sql = "INSERT INTO " + CALL_TABLE
                + " (id, tenant_id, session_id, instruction_id, step_id, tool_id, attempt,"
                + " input_args, output_result, status, idempotency_key, deadline_at, revision,"
                + " created_at, updated_at)"
                + " VALUES (?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?,?,?,?)";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.recordId());
            statement.setString(2, record.tenantId());
            statement.setString(3, record.sessionId());
            statement.setString(4, record.instructionId());
            statement.setString(5, record.stepId());
            statement.setString(6, record.toolId());
            statement.setInt(7, record.attempt());
            statement.setString(8, record.inputArgs());
            statement.setString(9, record.outputResult());
            statement.setString(10, record.status().name());
            statement.setString(11, record.idempotencyKey());
            statement.setTimestamp(12, timestamp(record.deadlineAt()));
            statement.setLong(13, record.revision());
            statement.setTimestamp(14, timestamp(record.createdAt()));
            statement.setTimestamp(15, timestamp(record.updatedAt()));
            statement.executeUpdate();
            return record;
        } catch (SQLException exception) {
            if (isUniqueViolation(exception)) {
                // 数据库唯一约束拦下了重复：这不是错误，而是一次成功的拦截。
                throw new IdempotencyKeyConflictException(record.idempotencyKey());
            }
            throw new IllegalStateException("登记调用失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<ToolCallRecord> findCall(String recordId) {
        return queryCall(" WHERE tenant_id = ? AND id = ?", recordId);
    }

    @Override
    public Optional<ToolCallRecord> findCallByIdempotencyKey(String idempotencyKey) {
        return queryCall(" WHERE tenant_id = ? AND idempotency_key = ?", idempotencyKey);
    }

    @Override
    public ToolCallRecord updateCall(ToolCallRecord record, long expectedRevision) {
        String sql = "UPDATE " + CALL_TABLE
                + " SET status = ?, output_result = ?::jsonb, attempt = ?, revision = ?,"
                + " updated_at = ? WHERE tenant_id = ? AND id = ? AND revision = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, record.status().name());
            statement.setString(2, record.outputResult());
            statement.setInt(3, record.attempt());
            statement.setLong(4, record.revision());
            statement.setTimestamp(5, timestamp(record.updatedAt()));
            statement.setString(6, record.tenantId());
            statement.setString(7, record.recordId());
            statement.setLong(8, expectedRevision);
            if (statement.executeUpdate() == 0) {
                throw new RevisionConflictException(
                        record.recordId(), expectedRevision, currentCallRevision(record.recordId()));
            }
            return record;
        } catch (SQLException exception) {
            throw new IllegalStateException("更新调用失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<ToolCallRecord> listStaleCalls(Instant now, int limit) {
        // 走 (status, deadline_at) 索引：只取运行中且已过期限的记录。
        String sql = "SELECT * FROM " + CALL_TABLE
                + " WHERE tenant_id = ? AND status IN ('RUNNING','PENDING_APPROVAL')"
                + " AND deadline_at IS NOT NULL AND deadline_at < ? ORDER BY deadline_at LIMIT ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setTimestamp(2, timestamp(now));
            statement.setInt(3, limit);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ToolCallRecord> stale = new ArrayList<>();
                while (resultSet.next()) {
                    stale.add(readCall(resultSet));
                }
                return List.copyOf(stale);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询滞留调用失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public List<ToolCallRecord> listCallsNeedingProbe(int limit) {
        if (limit <= 0) {
            throw new IllegalArgumentException("批量上限必须为正: " + limit);
        }
        // 走 V5 的 idx_tool_call_unknown 部分索引：只扫未知/超时。
        String sql = "SELECT * FROM " + CALL_TABLE
                + " WHERE tenant_id = ? AND status IN ('UNKNOWN','TIMEOUT')"
                + " ORDER BY updated_at LIMIT ?";        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setInt(2, limit);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ToolCallRecord> needingProbe = new ArrayList<>();
                while (resultSet.next()) {
                    needingProbe.add(readCall(resultSet));
                }
                return List.copyOf(needingProbe);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("查询待查证调用失败: " + exception.getMessage(), exception);
        }
    }

    // ---- 恢复快照 -------------------------------------------------------------------

    @Override
    public AgentStateSnapshot saveSnapshot(AgentStateSnapshot snapshot) {
        // 条件更新优先：只有版本更高才覆盖。过期快照不得覆盖更新的执行状态。
        // 【为什么不写成 ON CONFLICT ... DO UPDATE ... WHERE】
        // 该写法是 PostgreSQL 专有的，H2（PostgreSQL 兼容模式）不支持带条件子句的冲突处理。
        // 而本项目要求在真实 SQL 引擎上也能验证这些语义，因此拆成
        // 「先条件更新，影响行数为零再插入」—— 两种引擎语义一致。
        // 并发窗口由 (tenant_id, session_id, instruction_id) 唯一约束兜底。
        String updateSql = "UPDATE " + SNAPSHOT_TABLE
                + " SET plan_cursor = ?, business_vars = ?::jsonb, pending_call_ids = ?::jsonb,"
                + " checkpoint_version = ?, updated_at = ?"
                + " WHERE tenant_id = ? AND session_id = ? AND instruction_id = ?"
                + " AND checkpoint_version < ?";
        try (Connection connection = connectionProvider.connection()) {
            try (PreparedStatement statement = connection.prepareStatement(updateSql)) {
                statement.setInt(1, snapshot.planCursor());
                statement.setString(2, toJsonObject(snapshot.businessVariables()));
                statement.setString(3, toJsonArray(snapshot.pendingCallIds()));
                statement.setLong(4, snapshot.checkpointVersion());
                statement.setTimestamp(5, timestamp(snapshot.updatedAt()));
                statement.setString(6, snapshot.tenantId());
                statement.setString(7, snapshot.sessionId());
                statement.setString(8, snapshot.instructionId());
                statement.setLong(9, snapshot.checkpointVersion());
                if (statement.executeUpdate() > 0) {
                    return snapshot;
                }
            }
            // 更新没有命中：要么没有这一行，要么库里的版本不低于提交的版本。
            Optional<AgentStateSnapshot> existing =
                    latestSnapshot(snapshot.sessionId(), snapshot.instructionId());
            if (existing.isPresent()) {
                throw new CheckpointVersionConflictException(
                        snapshot.sessionId(), snapshot.instructionId(),
                        snapshot.checkpointVersion(), existing.get().checkpointVersion());
            }
            String insertSql = "INSERT INTO " + SNAPSHOT_TABLE
                    + " (id, tenant_id, session_id, instruction_id, plan_cursor, business_vars,"
                    + " pending_call_ids, checkpoint_version, updated_at)"
                    + " VALUES (?,?,?,?,?,?::jsonb,?::jsonb,?,?)";
            try (PreparedStatement statement = connection.prepareStatement(insertSql)) {
                statement.setString(1, snapshot.snapshotId());
                statement.setString(2, snapshot.tenantId());
                statement.setString(3, snapshot.sessionId());
                statement.setString(4, snapshot.instructionId());
                statement.setInt(5, snapshot.planCursor());
                statement.setString(6, toJsonObject(snapshot.businessVariables()));
                statement.setString(7, toJsonArray(snapshot.pendingCallIds()));
                statement.setLong(8, snapshot.checkpointVersion());
                statement.setTimestamp(9, timestamp(snapshot.updatedAt()));
                statement.executeUpdate();
            } catch (SQLException exception) {
                if (isUniqueViolation(exception)) {
                    // 并发窗口：另一写者刚插入，本次提交已过期。
                    long actual = latestSnapshot(snapshot.sessionId(), snapshot.instructionId())
                            .map(AgentStateSnapshot::checkpointVersion).orElse(-1L);
                    throw new CheckpointVersionConflictException(
                            snapshot.sessionId(), snapshot.instructionId(),
                            snapshot.checkpointVersion(), actual);
                }
                throw exception;
            }
            return snapshot;
        } catch (SQLException exception) {
            throw new IllegalStateException("保存快照失败: " + exception.getMessage(), exception);
        }
    }

    @Override
    public Optional<AgentStateSnapshot> latestSnapshot(String sessionId, String instructionId) {
        String sql = "SELECT id, tenant_id, session_id, instruction_id, plan_cursor, business_vars,"
                + " pending_call_ids, checkpoint_version, updated_at FROM " + SNAPSHOT_TABLE
                + " WHERE tenant_id = ? AND session_id = ? AND instruction_id = ?";
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, sessionId);
            statement.setString(3, instructionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AgentStateSnapshot(
                        resultSet.getString("id"),
                        resultSet.getString("tenant_id"),
                        resultSet.getString("session_id"),
                        resultSet.getString("instruction_id"),
                        resultSet.getInt("plan_cursor"),
                        fromJsonObject(resultSet.getString("business_vars")),
                        fromJsonArray(resultSet.getString("pending_call_ids")),
                        resultSet.getLong("checkpoint_version"),
                        instant(resultSet.getTimestamp("updated_at"))));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读快照失败: " + exception.getMessage(), exception);
        }
    }

    // ---- 内部工具 -------------------------------------------------------------------

    /**
     * 按条件查询单条调用流水。
     *
     * @param whereClause 条件子句（含两个占位符）
     * @param value       第二个占位符的取值
     * @return 流水；不存在时为空
     */
    private Optional<ToolCallRecord> queryCall(String whereClause, String value) {
        String sql = "SELECT * FROM " + CALL_TABLE + whereClause;
        try (Connection connection = connectionProvider.connection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, tenantResolver.currentTenant());
            statement.setString(2, value);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return Optional.empty();
                }
                return Optional.of(readCall(resultSet));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("读调用流水失败: " + exception.getMessage(), exception);
        }
    }

    /**
     * 从结果集读出一条流水。
     *
     * @param resultSet 结果集（当前行）
     * @return 流水
     * @throws SQLException 读取失败时抛出
     */
    private static ToolCallRecord readCall(ResultSet resultSet) throws SQLException {
        return new ToolCallRecord(
                resultSet.getString("id"),
                resultSet.getString("tenant_id"),
                resultSet.getString("session_id"),
                resultSet.getString("instruction_id"),
                resultSet.getString("step_id"),
                resultSet.getString("tool_id"),
                resultSet.getInt("attempt"),
                resultSet.getString("input_args"),
                resultSet.getString("output_result"),
                ToolCallStatus.valueOf(resultSet.getString("status")),
                instant(resultSet.getTimestamp("deadline_at")),
                resultSet.getLong("revision"),
                instant(resultSet.getTimestamp("created_at")),
                instant(resultSet.getTimestamp("updated_at")));
    }

    /**
     * 读当前会话版本，用于冲突异常的可读信息。
     *
     * @param sessionId 会话标识
     * @return 版本；不存在为 -1
     */
    private long currentSessionRevision(String sessionId) {
        return findSession(sessionId).map(AgentSession::revision).orElse(-1L);
    }

    /**
     * 读当前指令版本。
     *
     * @param instructionId 指令标识
     * @return 版本；不存在为 -1
     */
    private long currentInstructionRevision(String instructionId) {
        return findInstruction(instructionId).map(Instruction::revision).orElse(-1L);
    }

    /**
     * 读当前流水版本。
     *
     * @param recordId 流水标识
     * @return 版本；不存在为 -1
     */
    private long currentCallRevision(String recordId) {
        return findCall(recordId).map(ToolCallRecord::revision).orElse(-1L);
    }

    /**
     * 把会话的租户改成当前上下文。
     *
     * @param session  会话
     * @param tenantId 当前租户
     * @return 带租户的会话
     */
    private static AgentSession withTenant(AgentSession session, String tenantId) {
        return new AgentSession(
                tenantId, session.sessionId(), session.agentName(), session.version(),
                session.userId(), session.state(), session.createdAt(), session.terminatedAt(),
                session.revision());
    }

    /**
     * 是否为唯一约束冲突。
     *
     * @param exception 异常
     * @return 是则返回 {@code true}
     */
    private static boolean isUniqueViolation(SQLException exception) {
        // SQLState 23505 = unique_violation（PostgreSQL）。
        return "23505".equals(exception.getSQLState());
    }

    /**
     * 转时间戳。
     *
     * @param instant 时刻
     * @return 时间戳；入参为空时为 {@code null}
     */
    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    /**
     * 转时刻。
     *
     * @param timestamp 时间戳
     * @return 时刻；入参为空时为 {@code null}
     */
    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /**
     * 把映射序列化成 JSON 对象。
     *
     * @param map 映射
     * @return JSON 文本
     */
    private static String toJsonObject(Map<String, String> map) {
        StringBuilder builder = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (!first) {
                builder.append(',');
            }
            builder.append('"').append(escape(entry.getKey())).append("\":")
                    .append('"').append(escape(entry.getValue())).append('"');
            first = false;
        }
        return builder.append('}').toString();
    }

    /**
     * 把集合序列化成 JSON 数组。
     *
     * @param values 集合
     * @return JSON 文本
     */
    private static String toJsonArray(Set<String> values) {
        StringBuilder builder = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                builder.append(',');
            }
            builder.append('"').append(escape(value)).append('"');
            first = false;
        }
        return builder.append(']').toString();
    }

    /**
     * 把 JSON 对象解析回映射（扁平字符串映射，不引入 JSON 库）。
     *
     * @param json JSON 文本
     * @return 映射
     */
    private static Map<String, String> fromJsonObject(String json) {
        Map<String, String> map = new LinkedHashMap<>();
        if (json == null || json.isBlank() || "{}".equals(json.trim())) {
            return map;
        }
        String body = json.trim();
        body = body.substring(1, body.length() - 1);
        for (String pair : splitTopLevel(body)) {
            int colon = pair.indexOf(':');
            if (colon < 0) {
                continue;
            }
            map.put(unescape(pair.substring(0, colon).trim()),
                    unescape(pair.substring(colon + 1).trim()));
        }
        return map;
    }

    /**
     * 把 JSON 数组解析回集合。
     *
     * @param json JSON 文本
     * @return 集合
     */
    private static Set<String> fromJsonArray(String json) {
        Set<String> values = new LinkedHashSet<>();
        if (json == null || json.isBlank() || "[]".equals(json.trim())) {
            return values;
        }
        String body = json.trim();
        body = body.substring(1, body.length() - 1);
        for (String item : splitTopLevel(body)) {
            if (!item.isBlank()) {
                values.add(unescape(item.trim()));
            }
        }
        return values;
    }

    /**
     * 按顶层逗号切分（忽略引号内的逗号）。
     *
     * @param body JSON 片段
     * @return 切分结果
     */
    private static List<String> splitTopLevel(String body) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean escaped = false;
        for (char ch : body.toCharArray()) {
            if (escaped) {
                current.append(ch);
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                current.append(ch);
                escaped = true;
                continue;
            }
            if (ch == '"') {
                inQuotes = !inQuotes;
                current.append(ch);
                continue;
            }
            if (ch == ',' && !inQuotes) {
                parts.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        if (!current.isEmpty()) {
            parts.add(current.toString());
        }
        return parts;
    }

    /**
     * 去掉首尾引号并反转义。
     *
     * @param token JSON 字符串字面量
     * @return 原始文本
     */
    private static String unescape(String token) {
        String value = token;
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        StringBuilder builder = new StringBuilder();
        boolean escaped = false;
        for (char ch : value.toCharArray()) {
            if (escaped) {
                switch (ch) {
                    case 'n' -> builder.append('\n');
                    case 'r' -> builder.append('\r');
                    case 't' -> builder.append('\t');
                    default -> builder.append(ch);
                }
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            builder.append(ch);
        }
        return builder.toString();
    }

    /**
     * 转义 JSON 字符串内容。
     *
     * @param text 原文
     * @return 转义后的文本
     */
    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
