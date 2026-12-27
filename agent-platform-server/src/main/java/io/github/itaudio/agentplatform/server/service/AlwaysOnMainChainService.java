package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.RiskRule;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventRegistration;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnPriority;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * 常驻 Agent P0 主链路 —— 事件去重、单 Turn 独占、Fail-Closed 审批与单一对外出口。
 *
 * <p><b>为什么是编排服务而不是新框架</b>：所有执行事实、幂等键与审批规则
 * 均复用既有 `ExecutionUnitPort` 与 `ApprovalService`，本类只把入口与出口串成一条链路。
 *
 * <p><b>为什么用函数注入工具执行</b>：沙箱与具体 MCP 工具属于后续阶段；
 * 本服务只保证「调用前登记、门禁放行、调用后回写」这条不可绕过的路径。
 */
public final class AlwaysOnMainChainService {

    /** 租约默认有效期（秒）。 */
    public static final long LEASE_TTL_SECONDS = 60L;

    /** 单一对外出口工具标识。 */
    public static final String SEND_TO_USER_TOOL = "send_to_user";

    /** 对外投递内容键。 */
    private static final String TEXT_FIELD = "text";

    /** 事件去重存储。 */
    private final InboundEventStore eventStore;

    /** Turn 租约存储。 */
    private final TurnLeaseStore leaseStore;

    /** 对外投递存储。 */
    private final UserDeliveryStore deliveryStore;

    /** 执行单元。 */
    private final ExecutionUnitPort executionUnit;

    /** 审批服务。 */
    private final ApprovalService approvalService;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造主链路服务。
     *
     * @param eventStore      事件去重存储
     * @param leaseStore      Turn 租约存储
     * @param deliveryStore   对外投递存储
     * @param executionUnit   执行单元
     * @param approvalService 审批服务
     * @param clock           时钟
     */
    public AlwaysOnMainChainService(
            InboundEventStore eventStore,
            TurnLeaseStore leaseStore,
            UserDeliveryStore deliveryStore,
            ExecutionUnitPort executionUnit,
            ApprovalService approvalService,
            Clock clock) {
        this.eventStore = eventStore;
        this.leaseStore = leaseStore;
        this.deliveryStore = deliveryStore;
        this.executionUnit = executionUnit;
        this.approvalService = approvalService;
        this.clock = clock;
    }

    /**
     * 处理一条渠道事件。
     *
     * <p>重复投递直接返回既有登记与活跃租约，不创建第二条指令；
     * 同一会话已有活跃 Turn 时返回排队结果，不并发修改状态。
     *
     * @param event 渠道事件
     * @return 本次事件的处理结果
     */
    public EventHandlingResult handleEvent(InboundEvent event) {
        InboundEventRegistration registration = eventStore.register(event);
        if (registration.duplicate()) {
            return EventHandlingResult.duplicate(registration.event());
        }
        Instant now = clock.instant();
        Optional<TurnLease> active = leaseStore.activeLease(
                event.tenantId(), event.sessionId(), now);
        if (active.isPresent()) {
            return EventHandlingResult.queued(registration.event(), active.get(),
                    TurnPriority.fromTrust(event.trustLevel()));
        }
        String instructionId = "ins-" + event.eventId();
        if (executionUnit.store().findSession(event.sessionId()).isEmpty()) {
            executionUnit.start(new ExecutionUnitPort.StartCommand(
                    event.tenantId(), event.sessionId(), "always-on", "1.0.0",
                    "user", instructionId, textOf(event.payload()), now));
        }
        TurnLease lease = leaseStore.acquire(new TurnLease(
                TurnLease.LEASE_ID_PREFIX + event.eventId(), event.tenantId(), event.sessionId(),
                instructionId, "always-on-worker", TurnPriority.fromTrust(event.trustLevel()),
                now, now.plusSeconds(LEASE_TTL_SECONDS), null), now);
        return EventHandlingResult.started(registration.event(), lease);
    }

    /**
     * 在活跃租约下执行一个受保护的工具调用。
     *
     * <p>工具调用前先登记流水并检查风险门禁；高危动作在审批有效期内才执行，
     * 超时未决按 Fail-Closed 阻塞，绝不产生外部副作用。
     *
     * @param event        已登记的渠道事件
     * @param leaseId      Turn 租约标识
     * @param stepId       跨重试稳定的步骤标识
     * @param toolId       工具标识
     * @param actionType   动作类型
     * @param inputArgs    输入参数（JSON 文本）
     * @param toolExecutor 真正的工具执行器；未放行时不会被调用
     * @return 工具调用流水与执行结果
     */
    public ToolExecutionOutcome invokeTool(
            InboundEvent event, String leaseId, String stepId, String toolId,
            String actionType, String inputArgs, Function<String, String> toolExecutor) {
        verifyActiveLease(event, leaseId);
        String instructionId = "ins-" + event.eventId();
        String idempotencyKey = event.tenantId() + "|" + event.sessionId()
                + "|" + instructionId + "|" + stepId + "|" + toolId;
        String recordId = "call-" + idempotencyKey.hashCode();
        ToolCallRecord record = executionUnit.registerCall(new ExecutionUnitPort.RegisterCallCommand(
                recordId, event.tenantId(), event.sessionId(), instructionId, stepId,
                toolId, inputArgs, clock.instant().plusSeconds(LEASE_TTL_SECONDS),
                clock.instant()));
        if (record.status() != ToolCallStatus.RUNNING) {
            return new ToolExecutionOutcome(record, record.outputResult());
        }

        ToolRiskLevel riskLevel = RiskRule.levelOf(toolId, actionType);
        if (riskLevel.requiresHumanApproval()) {
            Optional<ApprovalRequest> existingApproval = approvalService.find(
                    "apr-" + event.eventId() + "-" + recordId);
            ApprovalRequest approval = existingApproval.orElseGet(() ->
                    approvalService.request(new ApprovalService.RequestCommand(
                            "apr-" + event.eventId() + "-" + recordId, event.tenantId(),
                            event.sessionId(), instructionId, recordId, toolId, actionType,
                            "always-on-agent", null,
                            "风险级别 " + riskLevel + "，需人工批准")));
            if (!approval.isEffectiveApproval(clock.instant())) {
                return new ToolExecutionOutcome(record, null);
            }
        }
        String output = toolExecutor.apply(inputArgs);
        executionUnit.completeCall(recordId, ToolCallStatus.SUCCESS, output, clock.instant());
        return new ToolExecutionOutcome(
                executionUnit.store().findCall(recordId).orElseThrow(), output);
    }

    /**
     * 通过唯一出口 `SendToUser` 向用户投递一条消息。
     *
     * @param event        已登记的渠道事件
     * @param leaseId      Turn 租约标识
     * @param deliveryId   跨重试稳定的投递事件标识
     * @param text         面向用户的文本
     * @return 有序投递事实
     */
    public UserDelivery sendToUser(
            InboundEvent event, String leaseId, String deliveryId, String text) {
        verifyActiveLease(event, leaseId);
        String payload = "{\"" + TEXT_FIELD + "\":\"" + escape(text) + "\"}";
        return deliveryStore.append(deliveryId, event.tenantId(), event.sessionId(),
                payload, SEND_TO_USER_TOOL, clock.instant());
    }

    /**
     * 释放一个 Turn 租约。
     *
     * @param event   已登记的渠道事件
     * @param leaseId 租约标识
     * @return 已释放租约
     */
    public TurnLease releaseLease(InboundEvent event, String leaseId) {
        return leaseStore.release(event.tenantId(), event.sessionId(), leaseId, clock.instant());
    }

    /**
     * 读取会话内序号大于 {@code afterSequence} 的对外投递。
     *
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param afterSequence 已见的最大序号
     * @param limit         最多返回条数
     * @return 投递列表
     */
    public List<UserDelivery> messages(String tenantId, String sessionId, long afterSequence, int limit) {
        return deliveryStore.messages(tenantId, sessionId, afterSequence, limit);
    }

    /**
     * 查询活跃租约。
     *
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @return 活跃租约；不存在时为空
     */
    public Optional<TurnLease> activeLease(String tenantId, String sessionId) {
        return leaseStore.activeLease(tenantId, sessionId, clock.instant());
    }

    /**
     * 校验租约仍属于本会话且活跃。
     *
     * @param event   渠道事件
     * @param leaseId 租约标识
     */
    private void verifyActiveLease(InboundEvent event, String leaseId) {
        TurnLease active = leaseStore.activeLease(event.tenantId(), event.sessionId(), clock.instant())
                .orElseThrow(() -> new IllegalStateException("会话无活跃租约: " + event.sessionId()));
        if (!active.leaseId().equals(leaseId)) {
            throw new IllegalStateException("租约不属于当前 Turn: " + leaseId);
        }
    }

    /**
     * 从 JSON 载荷中提取 `text` 字段（仅用于事件目标文本，不引入 JSON 库）。
     *
     * @param payload JSON 文本
     * @return 目标文本
     */
    private static String textOf(String payload) {
        int start = payload.indexOf("\"text\":\"");
        if (start < 0) {
            return payload;
        }
        int from = start + "\"text\":\"".length();
        int end = payload.indexOf('"', from);
        return end < 0 ? payload.substring(from) : payload.substring(from, end);
    }

    /**
     * 转义 JSON 字符串内容。
     *
     * @param text 原文
     * @return 转义后文本
     */
    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }

    /** 事件处理结果。 */
    public record EventHandlingResult(
            InboundEvent event, String outcome, Optional<TurnLease> lease,
            Optional<TurnPriority> priority) {

        /** 重复投递结果。 */
        static EventHandlingResult duplicate(InboundEvent event) {
            return new EventHandlingResult(event, "DUPLICATE", Optional.empty(), Optional.empty());
        }

        /** 排队结果。 */
        static EventHandlingResult queued(InboundEvent event, TurnLease active, TurnPriority priority) {
            return new EventHandlingResult(event, "QUEUED", Optional.of(active), Optional.of(priority));
        }

        /** 启动结果。 */
        static EventHandlingResult started(InboundEvent event, TurnLease lease) {
            return new EventHandlingResult(event, "STARTED", Optional.of(lease),
                    Optional.of(lease.priority()));
        }
    }

    /** 工具执行结果。 */
    public record ToolExecutionOutcome(ToolCallRecord record, String output) {
    }
}
