package io.github.itaudio.agentplatform.spi.execution.store;

import io.github.itaudio.agentplatform.spi.execution.AgentStateSnapshot;
import io.github.itaudio.agentplatform.spi.execution.Instruction;
import io.github.itaudio.agentplatform.spi.execution.Message;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import java.util.List;
import java.util.Optional;

/**
 * 执行事实的持久化 SPI。
 *
 * <p><b>租户过滤由实现方强制注入</b>：方法签名不含租户参数，
 * 与既有 {@code AgentSessionStore} 口径一致。
 *
 * <p><b>消息只追加</b>：本接口没有更新或删除消息的方法，
 * 数据库实现也不授予该权限 —— 约定必须由权限强制，而不是靠自觉。
 *
 * <p><b>版本条件更新</b>：会话、指令、流水、快照的更新都必须带期望版本，
 * 不匹配即抛出冲突异常且不改动数据。
 */
public interface ExecutionStore {

    // ---- 会话 -----------------------------------------------------------------------

    /**
     * 保存新会话。
     *
     * @param session 会话
     * @return 保存后的会话
     */
    AgentSession createSession(AgentSession session);

    /**
     * 查询会话。
     *
     * @param sessionId 会话标识
     * @return 会话；不存在或跨租户时为空
     */
    Optional<AgentSession> findSession(String sessionId);

    /**
     * 按版本条件更新会话。
     *
     * @param session          更新后的会话
     * @param expectedRevision 期望版本
     * @return 更新后的会话
     * @throws io.github.itaudio.agentplatform.spi.governance.store.SessionRevisionConflictException 版本冲突时抛出
     */
    AgentSession updateSession(AgentSession session, long expectedRevision);

    // ---- 指令 -----------------------------------------------------------------------

    /**
     * 保存新指令。
     *
     * @param instruction 指令
     * @return 保存后的指令
     */
    Instruction createInstruction(Instruction instruction);

    /**
     * 查询指令。
     *
     * @param instructionId 指令标识
     * @return 指令；不存在或跨租户时为空
     */
    Optional<Instruction> findInstruction(String instructionId);

    /**
     * 按版本条件更新指令。
     *
     * @param instruction      更新后的指令
     * @param expectedRevision 期望版本
     * @return 更新后的指令
     * @throws RevisionConflictException 版本冲突时抛出
     */
    Instruction updateInstruction(Instruction instruction, long expectedRevision);

    // ---- 消息 -----------------------------------------------------------------------

    /**
     * 追加消息。
     *
     * @param message 消息
     * @return 追加后的消息
     */
    Message appendMessage(Message message);

    /**
     * 分页读取消息。
     *
     * @param sessionId     会话标识
     * @param afterSequence 只返回序号大于该值的消息
     * @param limit         最多返回条数
     * @return 消息列表，按序号升序
     */
    List<Message> listMessages(String sessionId, long afterSequence, int limit);

    // ---- 调用流水 -------------------------------------------------------------------

    /**
     * 保存新流水。
     *
     * @param record 流水
     * @return 保存后的流水
     * @throws IdempotencyKeyConflictException 幂等键已存在时抛出
     */
    ToolCallRecord createCall(ToolCallRecord record);

    /**
     * 按标识查询流水。
     *
     * @param recordId 流水标识
     * @return 流水；不存在或跨租户时为空
     */
    Optional<ToolCallRecord> findCall(String recordId);

    /**
     * 按幂等键查询流水。
     *
     * @param idempotencyKey 幂等键
     * @return 流水；不存在时为空
     */
    Optional<ToolCallRecord> findCallByIdempotencyKey(String idempotencyKey);

    /**
     * 按版本条件更新流水。
     *
     * @param record           更新后的流水
     * @param expectedRevision 期望版本
     * @return 更新后的流水
     * @throws RevisionConflictException 版本冲突时抛出
     */
    ToolCallRecord updateCall(ToolCallRecord record, long expectedRevision);

    /**
     * 列出待处理的流水（运行中且已过期限）。
     *
     * <p>恢复守护靠它找到「可能已经发生但没回写结果」的调用。
     *
     * @param now   当前时刻
     * @param limit 最多返回条数
     * @return 流水列表
     */
    List<ToolCallRecord> listStaleCalls(java.time.Instant now, int limit);

    /**
     * 列出需要查证结果的流水（超时或未知）。
     *
     * <p><b>为什么必须有这个方法</b>：
     * {@link #listStaleCalls} 只按「运行中且已过期限」筛选，
     * 而结果未知的调用恰恰<b>不一定</b>超期（例如对方回了错误码但我们无法判断是否生效）。
     * 少了这条查询，未知态就永远没人找得到，只能靠人偶然发现。
     *
     * @param limit 最多返回条数
     * @return 流水列表（按更新时刻升序）
     */
    List<ToolCallRecord> listCallsNeedingProbe(int limit);

    // ---- 恢复快照 -------------------------------------------------------------------

    /**
     * 保存快照（按检查点版本条件更新）。
     *
     * @param snapshot 快照
     * @return 保存后的快照
     * @throws CheckpointVersionConflictException 版本过期时抛出
     */
    AgentStateSnapshot saveSnapshot(AgentStateSnapshot snapshot);

    /**
     * 读取最新快照。
     *
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @return 最新快照；不存在时为空
     */
    Optional<AgentStateSnapshot> latestSnapshot(String sessionId, String instructionId);
}
