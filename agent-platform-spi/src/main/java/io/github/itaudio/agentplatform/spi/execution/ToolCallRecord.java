package io.github.itaudio.agentplatform.spi.execution;

import java.time.Instant;

/**
 * 工具调用流水 —— 「这一次实际发生了什么」的记录。
 *
 * <p><b>与工具定义分离</b>：工具定义（Schema / 权限 / 超时）归工具注册中心，
 * 本类型只管一次具体调用的账。把两者揉在一起，接 MCP 时改一处动全身。
 *
 * <p><b>先记账，再调用</b>：记录必须在发起外部调用<b>之前</b>以 {@link ToolCallStatus#RUNNING} 落库，
 * 调用结束后再补写结果。反过来（先调用后记账）在进程崩溃时会丢掉「动作可能已发生」的事实。
 *
 * <p><b>幂等键跨重试稳定</b>：由租户、会话、指令、步骤、工具共同决定，
 * <b>不含尝试次数</b>。若把 {@code attempt} 算进键里，每次重试都会得到新键，
 * 数据库唯一约束就形同虚设 —— 重复扣费正是这样发生的。
 *
 * @param recordId      流水标识
 * @param tenantId      租户标识
 * @param sessionId     所属会话
 * @param instructionId 所属指令
 * @param stepId        计划中的步骤标识
 * @param toolId        工具标识
 * @param attempt       同一逻辑步骤的第几次尝试（只是计数，不参与幂等键）
 * @param inputArgs     入参（JSON 文本）
 * @param outputResult  出参（JSON 文本）；未完成时为 {@code null}
 * @param status        调用状态
 * @param deadlineAt    调用期限；无限期时为 {@code null}
 * @param revision      乐观锁版本
 * @param createdAt     登记时刻
 * @param updatedAt     更新时刻
 */
public record ToolCallRecord(
        String recordId,
        String tenantId,
        String sessionId,
        String instructionId,
        String stepId,
        String toolId,
        int attempt,
        String inputArgs,
        String outputResult,
        ToolCallStatus status,
        Instant deadlineAt,
        long revision,
        Instant createdAt,
        Instant updatedAt) {

    /**
     * 构造并校验调用流水。
     *
     * @throws IllegalArgumentException 必填项缺失、尝试次数非正、或入参为空时抛出
     */
    public ToolCallRecord {
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("流水标识不能为空");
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
        if (stepId == null || stepId.isBlank()) {
            throw new IllegalArgumentException("步骤标识不能为空");
        }
        if (toolId == null || toolId.isBlank()) {
            throw new IllegalArgumentException("工具标识不能为空");
        }
        if (attempt < 1) {
            throw new IllegalArgumentException("尝试次数必须从 1 开始: " + attempt);
        }
        if (inputArgs == null) {
            throw new IllegalArgumentException("入参不能为空（无参数请用空 JSON 对象）");
        }
        if (status == null) {
            throw new IllegalArgumentException("调用状态不能为空");
        }
        if (revision < 0) {
            throw new IllegalArgumentException("乐观锁版本不能为负: " + revision);
        }
        if (createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("登记时刻与更新时刻不能为空");
        }
    }

    /**
     * 幂等键 —— <b>跨重试稳定</b>的唯一标识。
     *
     * <p>组成：{@code tenantId | sessionId | instructionId | stepId | toolId}。
     *
     * <p><b>为什么含租户</b>：不同租户可能使用相同的会话与步骤标识，
     * 不含租户就会出现「租户 B 的调用被租户 A 的记录拦截」。
     *
     * <p><b>为什么不含 attempt</b>：重试必须命中同一条记录，
     * 否则唯一约束拦不住重复副作用。
     *
     * @return 幂等键
     */
    public String idempotencyKey() {
        return idempotencyKeyOf(tenantId, sessionId, instructionId, stepId, toolId);
    }

    /**
     * 按组成部分计算幂等键。
     *
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @param stepId        步骤标识
     * @param toolId        工具标识
     * @return 幂等键
     */
    public static String idempotencyKeyOf(
            String tenantId, String sessionId, String instructionId, String stepId, String toolId) {
        return String.join("|", tenantId, sessionId, instructionId, stepId, toolId);
    }

    /**
     * 是否已超过调用期限。
     *
     * @param now 当前时刻
     * @return 有期限且已过期返回 {@code true}
     */
    public boolean isOverdue(Instant now) {
        return deadlineAt != null && now != null && now.isAfter(deadlineAt);
    }

    /**
     * 回写调用结果。
     *
     * @param result 调用结果状态
     * @param output 出参（JSON 文本）；可为 {@code null}
     * @param now    更新时刻
     * @return 更新后的流水
     * @throws IllegalStateException 已是终结状态时抛出（迟到的结果只能追加审计事实）
     */
    public ToolCallRecord complete(ToolCallStatus result, String output, Instant now) {
        if (status.isFinal()) {
            throw new IllegalStateException(
                    "调用流水已是终结状态 " + status + "，迟到的结果只能追加审计事实，不得改写主记录");
        }
        if (result == null || !result.isFinal()) {
            throw new IllegalArgumentException("回写结果必须是终结状态: " + result);
        }
        return new ToolCallRecord(
                recordId, tenantId, sessionId, instructionId, stepId, toolId, attempt,
                inputArgs, output, result, deadlineAt, revision + 1, createdAt, now);
    }

    /**
     * 同一逻辑步骤的下一次尝试。
     *
     * <p>幂等键<b>不变</b>（只有尝试次数递增）—— 这正是防重的根据。
     *
     * @param now 登记时刻
     * @return 新的流水
     */
    public ToolCallRecord nextAttempt(Instant now) {
        return new ToolCallRecord(
                recordId, tenantId, sessionId, instructionId, stepId, toolId, attempt + 1,
                inputArgs, null, ToolCallStatus.RUNNING, deadlineAt, revision + 1, createdAt, now);
    }

    /**
     * 依据查证结论对<b>结果未知</b>的调用做出裁决。
     *
     * <p><b>为什么这不是「改写终态」</b>：
     * {@link #complete} 拒绝改写终态，是为了防止<b>迟到</b>的结果覆盖已定论的事实。
     * 而未知态本身不是一个结论，只是「我们还不知道该记什么」——
     * 查证之后把它落成一个确定的结论，恰恰是审计要求的那一步。
     *
     * <p><b>但它仍然受严格限制</b>：
     * <ul>
     *   <li>只能从 {@code UNKNOWN}/{@code TIMEOUT} 出发；</li>
     *   <li>目标必须是「已发生 / 未发生 / 转人工」三者之一；</li>
     *   <li>每一次裁决都递增版本并记录原因，不会静默覆盖。</li>
     * </ul>
     *
     * @param decided 裁决结论
     * @param output  说明载荷（JSON 文本）
     * @param now     裁决时刻
     * @return 裁决后的流水
     * @throws IllegalStateException 当前状态不是结果未知时抛出
     */
    public ToolCallRecord resolveUnknown(
            ToolCallStatus decided, String output, Instant now) {
        if (status != ToolCallStatus.UNKNOWN && status != ToolCallStatus.TIMEOUT) {
            throw new IllegalStateException(
                    "只有结果未知的调用才能被裁决，当前状态: " + status);
        }
        boolean allowedTarget = decided == ToolCallStatus.SUCCESS
                || decided == ToolCallStatus.FAILED
                || decided == ToolCallStatus.PENDING_APPROVAL;
        if (!allowedTarget) {
            throw new IllegalArgumentException(
                    "裁决结论只能是已发生、未发生或转人工: " + decided);
        }
        return new ToolCallRecord(
                recordId, tenantId, sessionId, instructionId, stepId, toolId, attempt,
                inputArgs, output, decided, deadlineAt, revision + 1, createdAt, now);
    }
}
