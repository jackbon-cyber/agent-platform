package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalDecisionConflictException;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 审批服务 —— 人机协同（HITL）的人工介入入口。
 *
 * <p><b>它解决什么问题</b>：审批单与门禁的判定逻辑早已存在，但<b>没有人能碰到它们</b>：
 * 没有入口时，待审批的调用只能永远停在「等人工」，人工却不出现。
 * 本服务把「申请 → 查询 → 批准 / 拒绝」这条链路暴露出来。
 *
 * <p><b>决定不可逆</b>：批准或拒绝之后再改判，会留下「这个人到底授权过什么」的歧义。
 * 存储层的条件更新保证了并发下的第二个决定会失败而不是覆盖，
 * 本服务不吞掉那个冲突，而是让调用方看到它（HTTP 409）。
 *
 * <p><b>过期是算出来的</b>：本服务不写「过期」状态 ——
 * 那需要一个永不停跑的后台任务，而任务一旦没跑，失效的批准就会被当成有效。
 * 查询与放行判定都以当前时刻计算。
 *
 * <p><b>审批通过不等于可以执行两次</b>：批准回答的是「这件事该做」，
 * 幂等边界回答的是「只能做一次」。两者独立，本服务只负责前者。
 */
public final class ApprovalService {

    /** 默认批准有效期。
     *
     * <p>一小时：高危动作的批准不该长期有效，
     * 但也不该短到人刚看完上下文就过期。
     */
    public static final Duration DEFAULT_APPROVAL_TTL = Duration.ofHours(1);

    /** 高危不可撤销动作的 Fail-Closed 窗口：15 秒内无人决定即默认拒绝。 */
    public static final Duration HIGH_RISK_APPROVAL_TTL = Duration.ofSeconds(15);

    /** 审批存储。 */
    private final ApprovalStore approvalStore;

    /** 审计服务。 */
    private final AuditService auditService;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造审批服务。
     *
     * @param approvalStore 审批存储；不可为 {@code null}
     * @param auditService  审计服务；不可为 {@code null}
     * @param clock         时钟；为 {@code null} 时使用 UTC 系统时钟
     * @throws IllegalArgumentException 存储或审计为空时抛出
     */
    public ApprovalService(
            ApprovalStore approvalStore, AuditService auditService, Clock clock) {
        if (approvalStore == null) {
            throw new IllegalArgumentException("审批存储不能为空");
        }
        if (auditService == null) {
            throw new IllegalArgumentException("审计服务不能为空");
        }
        this.approvalStore = approvalStore;
        this.auditService = auditService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * 为一次工具调用申请审批。
     *
     * <p><b>风险级别不由调用方决定</b>：调用方说「这个工具是只读的」并不能让它变成只读的。
     * 级别由工具标识与动作类型经风险规则判定得出，
     * 调用方即使传了级别也会被判定的结果覆盖。
     *
     * <p><b>同一调用已有待审批单时不新建</b>：返回既有那张。
     * 否则会出现两张互相矛盾的待审批单，而执行方无法判断该信哪一张。
     *
     * @param command 申请命令
     * @return 审批单（新建或既有）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ApprovalRequest request(RequestCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("审批申请不能为空");
        }
        Instant now = clock.instant();
        ToolRiskLevel riskLevel =
                io.github.itaudio.agentplatform.spi.guardrails.RiskRule.levelOf(
                        command.toolId(), command.actionType());

        Optional<ApprovalRequest> pending =
                approvalStore.findLatestByToolCall(command.toolCallId())
                        .filter(existing -> existing.status() == ApprovalStatus.PENDING)
                        .filter(existing -> !existing.isExpired(now));
        if (pending.isPresent()) {
            // 已有待审批单：不新建第二张，避免「两张单子说什么才对」的歧义。
            return pending.get();
        }

        Instant expiresAt = command.expiresAt() == null
                ? now.plus(riskLevel == ToolRiskLevel.HIGH_RISK
                        ? HIGH_RISK_APPROVAL_TTL
                        : DEFAULT_APPROVAL_TTL)
                : command.expiresAt();
        ApprovalRequest created = approvalStore.create(new ApprovalRequest(
                command.approvalId(),
                command.tenantId(),
                command.sessionId(),
                command.instructionId(),
                command.toolCallId(),
                command.toolId(),
                riskLevel,
                command.requestedBy(),
                now,
                expiresAt,
                ApprovalStatus.PENDING,
                null,
                null,
                command.reason()));
        auditService.record(
                command.requestedBy(),
                AuditAction.TOOL_INVOKED,
                command.toolId(),
                AuditResult.SUCCESS,
                "申请人工审批：调用 " + command.toolCallId()
                        + "，风险级别 " + riskLevel + "，理由：" + command.reason());
        return created;
    }

    /**
     * 按标识查询审批单。
     *
     * @param approvalId 审批单标识
     * @return 审批单；不存在或跨租户时为空
     */
    public Optional<ApprovalRequest> find(String approvalId) {
        return approvalStore.find(approvalId).map(this::applyComputedExpiration);
    }

    /**
     * 按计算口径把超时的待审批单解释为 `EXPIRED`。
     *
     * <p><b>为什么不写回数据库</b>：过期由当前时刻计算，不依赖后台定时任务；
     * 后台任务停摆时也不能把失效批准当成有效。数据库记录保持 PENDING 原貌，
     * 审计仍能看到它曾经待审批，而门禁看到的是不可执行的 `EXPIRED`。
     *
     * @param approval 原始审批单
     * @return 计算后的审批单
     */
    private ApprovalRequest applyComputedExpiration(ApprovalRequest approval) {
        if (approval.status() == ApprovalStatus.PENDING && approval.isExpired(clock.instant())) {
            return approval.expire(approval.expiresAt());
        }
        return approval;
    }

    /**
     * 列出待审批（未决定且未过期）。
     *
     * @param limit 最多返回条数
     * @return 审批单列表，按申请时刻升序
     * @throws IllegalArgumentException 上限非正时抛出
     */
    public List<ApprovalRequest> listPending(int limit) {
        return approvalStore.listPending(clock.instant(), limit);
    }

    /**
     * 批准一张审批单。
     *
     * @param approvalId 审批单标识
     * @param decidedBy  决定人
     * @param note       说明；可为 {@code null}
     * @return 批准后的审批单
     * @throws ApprovalNotFoundException        审批单不存在时抛出
     * @throws ApprovalDecisionConflictException 已被他人决定时抛出
     * @throws IllegalArgumentException         决定人为空时抛出
     */
    public ApprovalRequest approve(String approvalId, String decidedBy, String note) {
        return decide(approvalId, decidedBy, note, true);
    }

    /**
     * 拒绝一张审批单。
     *
     * <p><b>拒绝必须说明理由</b>：没有理由的拒绝无法让申请人改进，
     * 也无法让审计回答「为什么没做」。
     *
     * @param approvalId 审批单标识
     * @param decidedBy  决定人
     * @param note       拒绝理由
     * @return 拒绝后的审批单
     * @throws ApprovalNotFoundException        审批单不存在时抛出
     * @throws ApprovalDecisionConflictException 已被他人决定时抛出
     * @throws IllegalArgumentException         决定人为空或未说明理由时抛出
     */
    public ApprovalRequest reject(String approvalId, String decidedBy, String note) {
        return decide(approvalId, decidedBy, note, false);
    }

    /**
     * 作出决定的共用路径。
     *
     * @param approvalId 审批单标识
     * @param decidedBy  决定人
     * @param note       说明
     * @param approve    {@code true} 批准，{@code false} 拒绝
     * @return 决定后的审批单
     */
    private ApprovalRequest decide(
            String approvalId, String decidedBy, String note, boolean approve) {
        ApprovalRequest existing = find(approvalId)
                .orElseThrow(() -> new ApprovalNotFoundException(approvalId));
        Instant now = clock.instant();
        if (existing.status() == ApprovalStatus.EXPIRED) {
            throw new ApprovalDecisionConflictException(
                    approvalId, "审批已超时失效（Fail-Closed），不得改判；请重新申请");
        }
        // 记录自身的规则判定决定是否合法（已决定不可改判、拒绝须有理由）。
        ApprovalRequest decided = approve
                ? existing.approve(decidedBy, note, now)
                : existing.reject(decidedBy, note, now);
        ApprovalRequest saved = approvalStore.saveDecision(decided);
        auditService.record(
                decidedBy,
                AuditAction.PERMISSION_DENIED,
                saved.toolId(),
                approve ? AuditResult.SUCCESS : AuditResult.DENIED,
                (approve ? "批准" : "拒绝") + "人工审批 " + approvalId
                        + "（调用 " + saved.toolCallId() + "）："
                        + (note == null ? "" : note));
        return saved;
    }

    /**
     * 审批申请命令。
     *
     * @param approvalId    审批单标识
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @param toolCallId    调用流水标识
     * @param toolId        工具标识
     * @param actionType    动作类型；可为 {@code null}（仅按工具标识判风险）
     * @param requestedBy   请求人
     * @param expiresAt     有效期限；为 {@code null} 时取 {@link #DEFAULT_APPROVAL_TTL}
     * @param reason        申请理由
     */
    public record RequestCommand(
            String approvalId,
            String tenantId,
            String sessionId,
            String instructionId,
            String toolCallId,
            String toolId,
            String actionType,
            String requestedBy,
            Instant expiresAt,
            String reason) {

        /**
         * 构造并校验命令。
         *
         * @throws IllegalArgumentException 必填缺失时抛出
         */
        public RequestCommand {
            if (approvalId == null || approvalId.isBlank()) {
                throw new IllegalArgumentException("审批单标识不能为空");
            }
            if (toolCallId == null || toolCallId.isBlank()) {
                throw new IllegalArgumentException("调用流水标识不能为空");
            }
            if (toolId == null || toolId.isBlank()) {
                throw new IllegalArgumentException("工具标识不能为空");
            }
            if (requestedBy == null || requestedBy.isBlank()) {
                throw new IllegalArgumentException("请求人不能为空");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("申请理由不能为空");
            }
        }
    }
}
