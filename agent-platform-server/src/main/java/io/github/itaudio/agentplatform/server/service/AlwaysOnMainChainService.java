package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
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
import io.github.itaudio.agentplatform.spi.observability.ExecutionTrace;
import io.github.itaudio.agentplatform.spi.observability.ExecutionTraceCollector;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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

    /** 沙箱命令工具标识。 */
    public static final String SANDBOX_EXEC_TOOL = "sandbox_exec";

    /** 沙箱只读动作类型 —— 只读命令免于审批门禁。 */
    public static final String SANDBOX_READ_ACTION = "read";

    /** 沙箱命令 JSON 参数键。 */
    private static final String COMMAND_FIELD = "command";

    /** 沙箱标识 JSON 参数键。 */
    private static final String SANDBOX_ID_FIELD = "sandboxId";

    /** 沙箱默认标识。 */
    private static final String DEFAULT_SANDBOX_ID = "desktop";

    /** 默认提示词版本标识 —— 未提供归因时用于 Eval 样本与追踪。 */
    public static final String DEFAULT_PROMPT_VERSION_ID = "always-on-1.0.0";

    /** 默认模型版本标识 —— 未提供归因时用于 Eval 样本与追踪。 */
    public static final String DEFAULT_MODEL_VERSION_ID = "unknown";

    /** 沙箱能力；未装配时沙箱工具调用明确失败。 */
    private final SandboxCapability sandboxCapability;

    /** 对外投递内容键。 */
    private static final String TEXT_FIELD = "text";

    /** 只读沙箱命令白名单 —— 仅用于门禁分级，不替代沙箱自身隔离。 */
    private static final List<String> READ_ONLY_COMMAND_PREFIXES = List.of(
            "ls", "cat", "head", "tail", "pwd", "find", "wc", "echo");

    /** 只读判定中禁止出现的元字符 —— 出现即视为有副作用。 */
    private static final List<String> READ_ONLY_FORBIDDEN_MARKERS = List.of(
            ";", "|", "&&", "||", ">", "<", "$(", "`", "\n", "\r");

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

    /** 评估数据集端口；未装配时不沉淀 Eval 样本。 */
    private final EvalDatasetPort evalDatasetPort;

    /** 时钟。 */
    private final Clock clock;

    /**
     * 构造主链路服务（不接入沙箱 —— 兼容既有调用方）。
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
        this(eventStore, leaseStore, deliveryStore, executionUnit, approvalService, clock,
                null, null);
    }

    /**
     * 构造主链路服务（可接入沙箱工具调用）。
     *
     * @param eventStore       事件去重存储
     * @param leaseStore       Turn 租约存储
     * @param deliveryStore    对外投递存储
     * @param executionUnit    执行单元
     * @param approvalService  审批服务
     * @param clock            时钟
     * @param sandboxCapability 沙箱能力；为 {@code null} 时沙箱工具不可用
     */
    public AlwaysOnMainChainService(
            InboundEventStore eventStore,
            TurnLeaseStore leaseStore,
            UserDeliveryStore deliveryStore,
            ExecutionUnitPort executionUnit,
            ApprovalService approvalService,
            Clock clock,
            SandboxCapability sandboxCapability) {
        this(eventStore, leaseStore, deliveryStore, executionUnit, approvalService, clock,
                sandboxCapability, null);
    }

    /**
     * 构造主链路服务（完整装配：沙箱工具调用与 Eval 飞轮）。
     *
     * @param eventStore       事件去重存储
     * @param leaseStore       Turn 租约存储
     * @param deliveryStore    对外投递存储
     * @param executionUnit    执行单元
     * @param approvalService  审批服务
     * @param clock            时钟
     * @param sandboxCapability 沙箱能力；为 {@code null} 时沙箱工具不可用
     * @param evalDatasetPort  评估数据集端口；为 {@code null} 时不沉淀失败样本
     */
    public AlwaysOnMainChainService(
            InboundEventStore eventStore,
            TurnLeaseStore leaseStore,
            UserDeliveryStore deliveryStore,
            ExecutionUnitPort executionUnit,
            ApprovalService approvalService,
            Clock clock,
            SandboxCapability sandboxCapability,
            EvalDatasetPort evalDatasetPort) {
        this.eventStore = eventStore;
        this.leaseStore = leaseStore;
        this.deliveryStore = deliveryStore;
        this.executionUnit = executionUnit;
        this.approvalService = approvalService;
        this.clock = clock;
        this.sandboxCapability = sandboxCapability;
        this.evalDatasetPort = evalDatasetPort;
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
        if (executionUnit.store().findCall(recordId).orElseThrow().status().isFinal()) {
            // 执行器已自行裁定终结态（如 FAILED / UNKNOWN），不再覆盖为 SUCCESS。
            return new ToolExecutionOutcome(
                    executionUnit.store().findCall(recordId).orElseThrow(), output);
        }
        executionUnit.completeCall(recordId, ToolCallStatus.SUCCESS, output, clock.instant());
        return new ToolExecutionOutcome(
                executionUnit.store().findCall(recordId).orElseThrow(), output);
    }

    /**
     * 在活跃租约下执行工具调用，并把失败沉淀为可回归的 Eval 样本。
     *
     * <p><b>内循环归因</b>：每次工具执行都采集一份带模型与提示词版本归属的追踪；
     * 可比较的失败（{@link ToolCallStatus#FAILED} / {@link ToolCallStatus#CANCELLED}）
     * 经默认脱敏后写入 {@link EvalDatasetPort}，回答「哪次模型/提示词改动导致变差」。
     * 审批未放行的调用保留 {@code RUNNING} 状态，没有结论可比，不生成样本。
     *
     * <p><b>失败不抛出</b>：调用抛 {@link RuntimeException} 时记为 {@code FAILED}
     * 并以错误 JSON 返回，保证下游 Eval 沉淀与追踪采集不被异常短路。
     *
     * @param event           已登记的渠道事件
     * @param leaseId         Turn 租约标识
     * @param stepId          跨重试稳定的步骤标识
     * @param toolId          工具标识
     * @param actionType      动作类型
     * @param inputArgs       输入参数（JSON 文本）
     * @param modelVersionId  模型版本标识；为空使用 {@link #DEFAULT_MODEL_VERSION_ID}
     * @param promptVersionId 提示词版本标识；为空使用 {@link #DEFAULT_PROMPT_VERSION_ID}
     * @param toolExecutor    真正的工具执行器；未放行时不会被调用
     * @return 工具调用流水、执行结果与版本归因
     */
    public ToolExecutionOutcome invokeToolWithEval(
            InboundEvent event, String leaseId, String stepId, String toolId,
            String actionType, String inputArgs,
            String modelVersionId, String promptVersionId,
            Function<String, String> toolExecutor) {
        return invokeToolWithEval(event, leaseId, stepId, toolId, actionType, inputArgs,
                modelVersionId, promptVersionId, null, toolExecutor);
    }

    /**
     * 在活跃租约下执行工具调用，并把失败沉淀到指定的评估数据集。
     *
     * @param event           已登记的渠道事件
     * @param leaseId         Turn 租约标识
     * @param stepId          跨重试稳定的步骤标识
     * @param toolId          工具标识
     * @param actionType      动作类型
     * @param inputArgs       输入参数（JSON 文本）
     * @param modelVersionId  模型版本标识；为空使用 {@link #DEFAULT_MODEL_VERSION_ID}
     * @param promptVersionId 提示词版本标识；为空使用 {@link #DEFAULT_PROMPT_VERSION_ID}
     * @param datasetVersion  评估数据集版本；为空使用数据集当前版本
     * @param toolExecutor    真正的工具执行器；未放行时不会被调用
     * @return 工具调用流水、执行结果与版本归因
     */
    public ToolExecutionOutcome invokeToolWithEval(
            InboundEvent event, String leaseId, String stepId, String toolId,
            String actionType, String inputArgs,
            String modelVersionId, String promptVersionId, String datasetVersion,
            Function<String, String> toolExecutor) {
        ToolExecutionOutcome outcome = invokeTool(
                event, leaseId, stepId, toolId, actionType, inputArgs, args -> {
                    try {
                        return toolExecutor.apply(args);
                    } catch (RuntimeException failure) {
                        // 在 invokeTool 尚可回写流水时先落 FAILED，再让 invokeTool 跳过 SUCCESS 回写。
                        String recordId = "call-" + (event.tenantId() + "|" + event.sessionId()
                                + "|ins-" + event.eventId() + "|" + stepId + "|" + toolId).hashCode();
                        String errorOutput = "{\"error\":\"" + escape(failure.getMessage() == null
                                ? failure.getClass().getSimpleName() : failure.getMessage()) + "\"}";
                        executionUnit.completeCall(recordId, ToolCallStatus.FAILED,
                                errorOutput, clock.instant());
                        return errorOutput;
                    }
                });
        ToolCallRecord finalRecord = executionUnit.store().findCall(
                "call-" + (event.tenantId() + "|" + event.sessionId()
                        + "|ins-" + event.eventId() + "|" + stepId + "|" + toolId).hashCode())
                .orElse(outcome.record());
        String effectiveModelVersion = isBlank(modelVersionId)
                ? DEFAULT_MODEL_VERSION_ID : modelVersionId;
        String effectivePromptVersion = isBlank(promptVersionId)
                ? DEFAULT_PROMPT_VERSION_ID : promptVersionId;
        ExecutionTrace trace = collectTrace(event, finalRecord, effectivePromptVersion);
        if (evalDatasetPort != null) {
            EvalSampleSink.recordFailures(evalDatasetPort, datasetVersion,
                    List.of(finalRecord), effectiveModelVersion, effectivePromptVersion);
        }
        return new ToolExecutionOutcome(finalRecord, outcome.output(),
                effectiveModelVersion, effectivePromptVersion, trace);
    }

    /**
     * 在活跃租约下执行沙箱工具调用，并把失败沉淀为可回归的 Eval 样本。
     *
     * @param event           已登记的渠道事件
     * @param leaseId         Turn 租约标识
     * @param stepId          跨重试稳定的步骤标识
     * @param inputArgs       含 {@code command} 与可选 {@code sandboxId} 的 JSON 参数
     * @param modelVersionId  模型版本标识；为空使用默认值
     * @param promptVersionId 提示词版本标识；为空使用默认值
     * @return 工具调用流水、沙箱输出与版本归因
     */
    public ToolExecutionOutcome invokeSandboxToolWithEval(
            InboundEvent event, String leaseId, String stepId, String inputArgs,
            String modelVersionId, String promptVersionId) {
        String command = jsonFieldOf(inputArgs, COMMAND_FIELD);
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("沙箱工具调用缺少 command 参数");
        }
        String sandboxId = jsonFieldOf(inputArgs, SANDBOX_ID_FIELD);
        String effectiveSandboxId = isBlank(sandboxId) ? DEFAULT_SANDBOX_ID : sandboxId;
        String actionType = readOnlyCommand(command) ? SANDBOX_READ_ACTION : "execute";
        return invokeToolWithEval(event, leaseId, stepId, SANDBOX_EXEC_TOOL, actionType,
                inputArgs, modelVersionId, promptVersionId, args -> {
                    if (sandboxCapability == null) {
                        throw new IllegalStateException("当前服务未装配沙箱能力，无法执行沙箱工具");
                    }
                    ensureSandboxExists(event.sessionId(), effectiveSandboxId);
                    io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution execution =
                            sandboxCapability.execute(
                                    event.sessionId(), effectiveSandboxId, command,
                                    "always-on-" + event.eventId() + "-" + stepId);
                    return "{\"exitCode\":" + execution.exitCode()
                            + ",\"output\":\"" + escape(execution.output()) + "\"}";
                });
    }

    /**
     * 从调用流水聚合带提示词版本归属的执行追踪。
     *
     * @param event           渠道事件
     * @param record          调用流水
     * @param promptVersionId 提示词版本标识
     * @return 执行追踪
     */
    private ExecutionTrace collectTrace(
            InboundEvent event, ToolCallRecord record, String promptVersionId) {
        return ExecutionTraceCollector.fromCalls(
                "trace-" + record.instructionId(), List.of(record), promptVersionId);
    }

    /**
     * 判断文本是否为空白。
     *
     * @param text 文本
     * @return 为 {@code null} 或空白返回 {@code true}
     */
    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    /**
     * 在活跃租约下执行沙箱工具调用 —— 复用同一条登记、门禁与幂等回写路径。
     *
     * <p><b>首次调用按需创建隔离沙箱</b>：沙箱不存在时按
     * {@link SandboxCapability} 的镜像白名单与会话隔离策略创建；
     * 已存在（含快照休眠）的实例沿用，不因工具调用重建工作区。
     * 只读 inspection 免于审批，写命令必须经 {@link RiskRule} 门禁。
     *
     * <p><b>会话隔离由沙箱能力保证</b>：{@code sessionId} 取自渠道事件，
     * 不接受工具入参里的会话标识，防止跨会话访问沙箱。
     *
     * @param event      已登记的渠道事件
     * @param leaseId    Turn 租约标识
     * @param stepId     跨重试稳定的步骤标识
     * @param inputArgs  含 {@code command} 与可选 {@code sandboxId} 的 JSON 参数
     * @return 工具调用流水与沙箱输出
     */
    public ToolExecutionOutcome invokeSandboxTool(
            InboundEvent event, String leaseId, String stepId, String inputArgs) {
        String command = jsonFieldOf(inputArgs, COMMAND_FIELD);
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("沙箱工具调用缺少 command 参数");
        }
        String sandboxId = jsonFieldOf(inputArgs, SANDBOX_ID_FIELD);
        String effectiveSandboxId = sandboxId == null || sandboxId.isBlank()
                ? DEFAULT_SANDBOX_ID : sandboxId;
        String actionType = readOnlyCommand(command) ? SANDBOX_READ_ACTION : "execute";
        return invokeTool(event, leaseId, stepId, SANDBOX_EXEC_TOOL, actionType, inputArgs,
                args -> {
                    if (sandboxCapability == null) {
                        throw new IllegalStateException("当前服务未装配沙箱能力，无法执行沙箱工具");
                    }
                    ensureSandboxExists(event.sessionId(), effectiveSandboxId);
                    io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution execution =
                            sandboxCapability.execute(
                                    event.sessionId(), effectiveSandboxId, command,
                                    "always-on-" + event.eventId() + "-" + stepId);
                    return "{\"exitCode\":" + execution.exitCode()
                            + ",\"output\":\"" + escape(execution.output()) + "\"}";
                });
    }

    /**
     * 确保当前会话的目标沙箱已存在。
     *
     * <p>沙箱不存在才创建；已休眠的实例由 {@link SandboxCapability#execute}
     * 自动从快照唤醒。镜像来自沙箱策略白名单中的首项，不接受模型入参指定，
     * 防止绕过镜像白名单。
     *
     * @param sessionId   会话标识
     * @param sandboxId   沙箱标识
     */
    private void ensureSandboxExists(String sessionId, String sandboxId) {
        if (sandboxCapability.suspendedSandboxes().contains(
                new SandboxIsolationKey(sessionId, sandboxId))) {
            return;
        }
        if (sandboxCapability.instances().containsKey(
                new SandboxIsolationKey(sessionId, sandboxId))) {
            return;
        }
        Set<String> allowed = sandboxCapability.policy().imageWhitelist();
        if (allowed.isEmpty()) {
            throw new IllegalStateException("沙箱镜像白名单为空，无法按需创建沙箱");
        }
        sandboxCapability.createSandbox(sessionId, sandboxId, allowed.iterator().next());
    }

    /**
     * 判断命令是否为只读 inspection —— 只读动作免于审批门禁。
     *
     * <p><b>保守判定</b>：只有以白名单只读命令开头且不含链式/重定向元字符的命令
     * 才被视为只读；任何管道、重定向、命令替换都按有副作用处理。
     *
     * @param command 命令行
     * @return 只读返回 {@code true}
     */
    private static boolean readOnlyCommand(String command) {
        String trimmed = command.trim();
        for (String forbidden : READ_ONLY_FORBIDDEN_MARKERS) {
            if (trimmed.contains(forbidden)) {
                return false;
            }
        }
        for (String prefix : READ_ONLY_COMMAND_PREFIXES) {
            if (trimmed.equals(prefix) || trimmed.startsWith(prefix + " ")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从 JSON 文本中提取一个字符串字段（仅用于工具入参，不引入 JSON 库）。
     *
     * @param json      JSON 文本
     * @param fieldName 字段名
     * @return 字段值；不存在时返回 {@code null}
     */
    private static String jsonFieldOf(String json, String fieldName) {
        if (json == null) {
            return null;
        }
        String marker = "\"" + fieldName + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) {
            return null;
        }
        int from = start + marker.length();
        StringBuilder value = new StringBuilder();
        for (int index = from; index < json.length(); index++) {
            char current = json.charAt(index);
            if (current == '"') {
                break;
            }
            if (current == '\\' && index + 1 < json.length()) {
                index++;
                char escaped = json.charAt(index);
                value.append(switch (escaped) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    default -> escaped;
                });
            } else {
                value.append(current);
            }
        }
        return value.toString();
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
    public record ToolExecutionOutcome(
            ToolCallRecord record,
            String output,
            String modelVersionId,
            String promptVersionId,
            ExecutionTrace trace) {

        /** 兼容既有调用方：不带版本归属与追踪。 */
        ToolExecutionOutcome(ToolCallRecord record, String output) {
            this(record, output, null, null, null);
        }
    }
}
