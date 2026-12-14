package io.github.itaudio.agentplatform.spi.execution;

import io.github.itaudio.agentplatform.spi.execution.store.ExecutionStore;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 执行单元端口 —— 一次 Agent 执行的用例入口。
 *
 * <p><b>它管什么</b>：把「创建执行 → 推进指令 → 登记调用 → 回写结果 → 存快照 → 收束」
 * 这段编排收敛到一个端口里，让上层不直接操作五张表。
 *
 * <p><b>它不管什么</b>：不调模型、不调具体工具。工具调用由既有的
 * {@code orchestration.mcp} / {@code orchestration.skill} 端口负责，
 * 本端口只在调用<b>前后</b>记账。
 *
 * <p><b>为什么端口而不是 Service</b>：编排逻辑要在不同部署形态下一致，
 * 且要能在内存实现与数据库实现之间替换。端口是这条规则的最小边界。
 */
public interface ExecutionUnitPort {

    /** 端口标识 —— 与 17 层映射中的执行单元归属一致。 */
    String PORT_ID = "execution.unit";

    /**
     * 本端口声明具备的能力。
     *
     * @return 能力集合
     */
    default Set<PortCapability> capabilities() {
        return Set.of();
    }

    /**
     * 是否以简化能力运行（如内存态），以及该事实必须显式可见。
     *
     * @return 降级运行返回 {@code true}
     */
    default boolean degraded() {
        return false;
    }

    /**
     * 底层存储。
     *
     * @return 存储实现
     */
    ExecutionStore store();

    /**
     * 开启一次执行：创建会话与首条指令，并写入用户消息。
     *
     * @param command 开启命令
     * @return 开启后的会话
     * @throws IllegalStateException 会话已处于终态时抛出
     */
    AgentSession start(StartCommand command);

    /**
     * 推进指令状态。
     *
     * <p>迁移必须经 {@link InstructionStateMachine} 校验；终态不可逆。
     *
     * @param instructionId 指令标识
     * @param target        目标状态
     * @param by            触发者
     * @param reason        迁移原因
     * @param now           迁移时刻
     * @return 迁移后的指令
     * @throws IllegalStateException 迁移不合法时抛出
     */
    Instruction advance(
            String instructionId, InstructionStatus target, String by, String reason, Instant now);

    /**
     * 登记一次工具调用（在外部调用<b>之前</b>）。
     *
     * <p>若幂等键已存在，返回既有记录而<b>不新建</b> —— 这是防重的根据。
     *
     * @param command 登记命令
     * @return 已登记的流水
     */
    ToolCallRecord registerCall(RegisterCallCommand command);

    /**
     * 回写调用结果。
     *
     * <p>已经是终结状态的记录<b>不得</b>被改写：迟到的结果只能追加审计事实。
     *
     * @param recordId 流水标识
     * @param status   结果状态
     * @param output   出参（JSON 文本）
     * @param now      更新时刻
     * @return 更新后的流水
     * @throws IllegalStateException 记录已是终结状态时抛出
     */
    ToolCallRecord completeCall(String recordId, ToolCallStatus status, String output, Instant now);

    /**
     * 保存恢复快照。
     *
     * <p>按 {@code checkpointVersion} 条件更新：过期快照不得覆盖更新的状态。
     *
     * @param snapshot 快照
     * @return 保存后的快照
     * @throws io.github.itaudio.agentplatform.spi.execution.store.CheckpointVersionConflictException
     *         版本过期时抛出
     */
    AgentStateSnapshot saveSnapshot(AgentStateSnapshot snapshot);

    /**
     * 读取会话最新的恢复快照。
     *
     * @param sessionId 会话标识
     * @param instructionId 指令标识
     * @return 最新快照；不存在时为空
     */
    Optional<AgentStateSnapshot> latestSnapshot(String sessionId, String instructionId);

    /**
     * 分页读取消息。
     *
     * <p>聚合根只维护一致性信息，消息按需分页读取。
     *
     * @param sessionId 会话标识
     * @param afterSequence 只返回序号大于该值的消息；从 0 开始
     * @param limit     最多返回条数
     * @return 消息列表，按序号升序
     */
    List<Message> messages(String sessionId, long afterSequence, int limit);

    /**
     * 收束执行：把会话置为终态。
     *
     * @param sessionId 会话标识
     * @param target    终态
     * @param now       收束时刻
     * @return 收束后的会话
     * @throws IllegalStateException 目标不是终态时抛出
     */
    AgentSession finish(String sessionId, io.github.itaudio.agentplatform.spi.governance.SessionState target, Instant now);

    /**
     * 开启命令。
     *
     * @param tenantId   租户标识
     * @param sessionId  会话标识
     * @param agentName  智能体名称
     * @param agentVersion 智能体版本
     * @param userId     主体标识
     * @param instructionId 首条指令标识
     * @param goal       用户原话
     * @param now        开启时刻
     */
    record StartCommand(
            String tenantId,
            String sessionId,
            String agentName,
            String agentVersion,
            String userId,
            String instructionId,
            String goal,
            Instant now) {

        /**
         * 构造并校验。

         * @throws IllegalArgumentException 必填项缺失时抛出
         */
        public StartCommand {
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("租户标识不能为空");
            }
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("会话标识不能为空");
            }
            if (agentName == null || agentName.isBlank()) {
                throw new IllegalArgumentException("智能体名称不能为空");
            }
            if (agentVersion == null || agentVersion.isBlank()) {
                throw new IllegalArgumentException("智能体版本不能为空");
            }
            if (userId == null || userId.isBlank()) {
                throw new IllegalArgumentException("主体标识不能为空");
            }
            if (instructionId == null || instructionId.isBlank()) {
                throw new IllegalArgumentException("指令标识不能为空");
            }
            if (goal == null || goal.isBlank()) {
                throw new IllegalArgumentException("指令目标不能为空");
            }
            if (now == null) {
                throw new IllegalArgumentException("开启时刻不能为空");
            }
        }
    }

    /**
     * 登记调用命令。
     *
     * @param recordId      流水标识
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @param stepId        步骤标识
     * @param toolId        工具标识
     * @param inputArgs     入参（JSON 文本）
     * @param deadlineAt    调用期限；可为 {@code null}
     * @param now           登记时刻
     */
    record RegisterCallCommand(
            String recordId,
            String tenantId,
            String sessionId,
            String instructionId,
            String stepId,
            String toolId,
            String inputArgs,
            Instant deadlineAt,
            Instant now) {

        /**
         * 构造并校验。

         * @throws IllegalArgumentException 必填项缺失时抛出
         */
        public RegisterCallCommand {
            if (recordId == null || recordId.isBlank()) {
                throw new IllegalArgumentException("流水标识不能为空");
            }
            if (tenantId == null || tenantId.isBlank()) {
                throw new IllegalArgumentException("租户标识不能为空");
            }
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("会话标识不能为空");
            }
            if (instructionId == null || instructionId.isBlank()) {
                throw new IllegalArgumentException("指令标识不能为空");
            }
            if (stepId == null || stepId.isBlank()) {
                throw new IllegalArgumentException("步骤标识不能为空");
            }
            if (toolId == null || toolId.isBlank()) {
                throw new IllegalArgumentException("工具标识不能为空");
            }
            if (inputArgs == null) {
                throw new IllegalArgumentException("入参不能为空");
            }
            if (now == null) {
                throw new IllegalArgumentException("登记时刻不能为空");
            }
        }

        /**
         * 本命令对应的幂等键。
         *
         * @return 幂等键
         */
        public String idempotencyKey() {
            return ToolCallRecord.idempotencyKeyOf(
                    tenantId, sessionId, instructionId, stepId, toolId);
        }
    }
}
