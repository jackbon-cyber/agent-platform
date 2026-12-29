package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.recovery.RecoveryScanScheduler;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.server.security.HarnessInvocationInterceptor;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
import io.github.itaudio.agentplatform.spi.governance.SessionEventType;
import io.github.itaudio.agentplatform.spi.governance.SessionState;
import io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 阶段 3 Harness 真实执行入口。
 *
 * <p><b>复用，不重造</b>：本控制器不驱动模型或工具，只把已验签的请求交给
 * {@link AgentRuntime#invoke}，并围绕它完成会话生命周期、审计留痕与证据汇总。
 * 框架 ReAct、模型提供方、MCP/Skill 与知识检索全部由既有装配链路完成。
 *
 * <p><b>为什么会话状态由本入口迁移</b>：{@link SessionManager} 只管理
 * {@code ACTIVE → TERMINATED} 的单向终止；「一次任务完成」是执行入口的语义，
 * 因此在真实调用返回成功后把会话迁移到 {@link SessionState#COMPLETED}，
 * 而不是把「终止会话」冒充「任务完成」。
 *
 * <p><b>为什么会话状态迁移不占用轮次</b>：{@code withTurn} 仅保护调用执行期，
 * 状态迁移在轮次释放后以乐观锁条件更新完成，避免嵌套持锁。
 */
@RestController
@RequestMapping("/api/v1/agents")
public final class AgentInvocationController {

    /** 六级上下文压缩引擎已实现的如实说明（证据中不再宣称未实现）。 */
    private static final String COMPACTION_ENGINE_STATUS =
            "SIX_LEVEL_COMPACTION_IMPLEMENTED";

    /** 恢复扫描默认关闭的说明。 */
    private static final String RECOVERY_SCAN_UNAVAILABLE = "RECOVERY_SCAN_NOT_ENABLED";

    /** 失败会话事件载荷前缀。 */
    private static final String FAILURE_EVENT_PREFIX = "执行失败: ";

    /** 完成会话事件载荷。 */
    private static final String COMPLETION_EVENT_PAYLOAD = "订单异常任务执行完成";

    /** 运行时装配入口。 */
    private final AgentRuntime agentRuntime;

    /** 会话生命周期管理器。 */
    private final SessionManager sessionManager;

    /** 会话存储 —— 乐观锁条件更新状态。 */
    private final AgentSessionStore sessionStore;

    /** 治理面审计服务。 */
    private final AuditService auditService;

    /** 版本存储 —— 读取已发布定义的压缩与会话策略。 */
    private final AgentVersionStore versionStore;

    /** 当前生效版本指针。 */
    private final CurrentVersionPointer currentVersions;

    /** 注册中心服务 —— 签名发布子入口复用既有发布逻辑。 */
    private final io.github.itaudio.agentplatform.server.service.AgentRegistryService registryService;

    /** 恢复扫描调度器；未启用时为空。 */
    private final ObjectProvider<RecoveryScanScheduler> recoveryScanScheduler;

    /**
     * 构造控制器。
     *
     * @param agentRuntime          运行时装配入口
     * @param sessionManager        会话管理器
     * @param sessionStore          会话存储
     * @param auditService          审计服务
     * @param versionStore          版本存储
     * @param currentVersions       当前生效版本指针
     * @param registryService      注册中心服务
     * @param recoveryScanScheduler 恢复扫描调度器（可选）
     */
    public AgentInvocationController(
            AgentRuntime agentRuntime,
            SessionManager sessionManager,
            AgentSessionStore sessionStore,
            AuditService auditService,
            AgentVersionStore versionStore,
            CurrentVersionPointer currentVersions,
            io.github.itaudio.agentplatform.server.service.AgentRegistryService registryService,
            ObjectProvider<RecoveryScanScheduler> recoveryScanScheduler) {
        this.agentRuntime = agentRuntime;
        this.sessionManager = sessionManager;
        this.sessionStore = sessionStore;
        this.auditService = auditService;
        this.versionStore = versionStore;
        this.currentVersions = currentVersions;
        this.registryService = registryService;
        this.recoveryScanScheduler = recoveryScanScheduler;
    }

    /**
     * 在签名执行入口下发布智能体版本 —— 注册中心本身不加鉴权（保持既有治理契约），
     * 但阶段 3 的跨租户定义发布必须经已验签声明归属租户。
     *
     * <p><b>为什么不直接调 {@code AgentController}</b>：它面向单租户治理面，
     * 不读签名声明；本子入口复用同一 {@link io.github.itaudio.agentplatform.server.service.AgentRegistryService}
     * 的发布逻辑，租户由 {@code TenantResolver} 从 HMAC 声明取得。
     *
     * @param request     发布请求
     * @param httpRequest 已通过 HMAC 验签的 HTTP 请求
     * @return 发布后的版本
     */
    @PostMapping("/invoke/publish")
    public ResponseEntity<AgentVersion> publish(
            @RequestBody AgentController.PublishRequest request, HttpServletRequest httpRequest) {
        String tenant = HarnessInvocationInterceptor.tenantOf(httpRequest);
        String actor = HarnessInvocationInterceptor.actorOf(httpRequest);
        AgentVersion published = registryService.publish(
                request.agentName(), request.version(), request.specYaml(),
                request.owner(), actor);
        if (!tenant.equals(published.tenantId())) {
            throw new SecurityException("发布租户与已验签声明不一致");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(published);
    }

    /**
     * 通过真实 Harness 链路执行一次智能体调用。
     *
     * @param request     调用请求
     * @param httpRequest 已通过 HMAC 验签的 HTTP 请求
     * @return 执行结果与可回溯证据
     */
    @PostMapping("/invoke")
    public ResponseEntity<InvocationResponse> invoke(
            @RequestBody InvokeRequest request, HttpServletRequest httpRequest) {
        String tenant = HarnessInvocationInterceptor.tenantOf(httpRequest);
        String actor = HarnessInvocationInterceptor.actorOf(httpRequest);
        requireValidRequest(request);
        String version = resolveVersion(request.agentName(), request.version());
        validateTenant(request.agentName(), version, tenant);
        String sessionId = ensureSession(request, version, actor);

        AgentInvoker.InvocationResult result;
        try {
            result = sessionManager.withTurn(
                    sessionId, () -> agentRuntime.invoke(
                            request.agentName(), version, sessionId, request.input()));
        } catch (RuntimeException failure) {
            return ResponseEntity.ok(handleFailure(
                    request.agentName(), sessionId, actor, failure.getMessage(), tenant, version));
        }
        if (!result.success()) {
            return ResponseEntity.ok(handleFailure(
                    request.agentName(), sessionId, actor, result.error(), tenant, version));
        }
        completeSession(sessionId, request.agentName(), actor);
        ExecutionEvidence evidence = evidenceOf(request.agentName(), version);
        return ResponseEntity.ok(InvocationResponse.succeeded(
                request.agentName(), version, sessionId, tenant, actor,
                result.output(), evidence, sessionManager.events(sessionId)));
    }

    /**
     * 查询某会话的可回溯执行证据。
     *
     * @param sessionId   会话标识
     * @param httpRequest 已验签请求
     * @return 执行证据；会话不存在时返回 404，跨租户时返回 403
     */
    @GetMapping("/invoke/evidence/{sessionId}")
    public ResponseEntity<ExecutionEvidence> evidence(
            @PathVariable("sessionId") String sessionId, HttpServletRequest httpRequest) {
        String tenant = HarnessInvocationInterceptor.tenantOf(httpRequest);
        AgentSession session = sessionManager.find(sessionId)
                .orElseThrow(() -> new io.github.itaudio.agentplatform.runtime.session
                        .SessionNotFoundException(sessionId));
        if (!tenant.equals(session.tenantId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        ExecutionEvidence base = evidenceOf(session.agentName(), session.version());
        return ResponseEntity.ok(new ExecutionEvidence(
                session.sessionId(), session.tenantId(), session.agentName(), session.version(),
                session.state(), base.modelProvider(), base.compaction(), base.recoveryScan(),
                base.approvalAuditCount(), base.notImplemented(),
                sessionManager.events(session.sessionId())));
    }

    /**
     * 校验请求必填项。
     *
     * @param request 调用请求
     */
    private static void requireValidRequest(InvokeRequest request) {
        if (request == null || request.agentName() == null || request.agentName().isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (request.input() == null || request.input().isBlank()) {
            throw new IllegalArgumentException("调用输入不能为空");
        }
    }

    /**
     * 当调用方未显式指定版本时取注册中心指针的生效版本。
     *
     * @param agentName 智能体名称
     * @param version   显式版本；可为空
     * @return 实际版本
     */
    private String resolveVersion(String agentName, String version) {
        if (version != null && !version.isBlank()) {
            return version;
        }
        return currentVersions.get(agentName)
                .orElseThrow(() -> new IllegalStateException("智能体没有生效版本: " + agentName));
    }

    /**
     * 校验令牌租户与目标版本所属租户一致 —— 跨租户直接拒绝，不触发执行。
     *
     * @param agentName 智能体名称
     * @param version   版本号
     * @param tenant    已验签租户
     */
    private void validateTenant(String agentName, String version, String tenant) {
        io.github.itaudio.agentplatform.spi.governance.AgentVersion published =
                versionStore.find(agentName, version)
                        .orElseThrow(() -> new IllegalStateException(
                                "智能体版本不存在: " + agentName + "@" + version));
        if (!tenant.equals(published.tenantId())) {
            throw new SecurityException("跨租户执行被拒绝");
        }
    }

    /**
     * 创建或续用会话；显式会话归属其它租户或主体时拒绝。
     *
     * @param request 调用请求
     * @param version 已解析版本
     * @param actor   已验签主体
     * @return 会话标识
     */
    private String ensureSession(InvokeRequest request, String version, String actor) {
        if (request.sessionId() == null || request.sessionId().isBlank()) {
            return sessionManager.create(request.agentName(), version, actor).sessionId();
        }
        AgentSession existing = sessionManager.find(request.sessionId())
                .orElseThrow(() -> new io.github.itaudio.agentplatform.runtime.session
                        .SessionNotFoundException(request.sessionId()));
        if (!actor.equals(existing.userId())) {
            throw new SecurityException("会话主体与已验签身份不一致");
        }
        if (existing.state() == SessionState.ACTIVE) {
            sessionManager.resume(existing.sessionId());
        }
        // 终态会话（FAILED / COMPLETED）允许沿用标识重试，历史不被重置。
        return existing.sessionId();
    }

    /**
     * 处理一次失败：写会话事件、记治理审计，返回可重试的 FAILED 响应。
     *
     * @param agentName 智能体名称
     * @param sessionId 会话标识
     * @param actor     主体
     * @param error     失败原因
     * @param tenant    租户
     * @param version   版本
     * @return 失败响应
     */
    private InvocationResponse handleFailure(
            String agentName, String sessionId, String actor, String error,
            String tenant, String version) {
        String message = error == null ? "未知错误" : error;
        sessionManager.find(sessionId).ifPresent(session ->
                sessionManager.record(session, SessionEventType.RUN_FAILED,
                        FAILURE_EVENT_PREFIX + message));
        auditService.record(actor, AuditAction.RUN_FAILED,
                agentName, AuditResult.FAILURE, message);
        return InvocationResponse.failed(
                agentName, version, sessionId, tenant, actor, message,
                sessionManager.events(sessionId));
    }

    /**
     * 把会话迁移到 {@link SessionState#COMPLETED} 并留痕。
     *
     * @param sessionId 会话标识
     * @param agentName 智能体名称
     * @param actor     主体
     */
    private void completeSession(String sessionId, String agentName, String actor) {
        AgentSession session = sessionManager.find(sessionId)
                .orElseThrow(() -> new io.github.itaudio.agentplatform.runtime.session
                        .SessionNotFoundException(sessionId));
        if (session.state() != SessionState.ACTIVE) {
            return;
        }
        AgentSession completed = session.withState(SessionState.COMPLETED, java.time.Instant.now());
        sessionStore.update(completed, session.revision());
        sessionManager.record(completed, SessionEventType.OUTPUT_PRODUCED, COMPLETION_EVENT_PAYLOAD);
        auditService.record(actor, AuditAction.RUN_SUCCEEDED, agentName,
                AuditResult.SUCCESS, "会话 " + sessionId + " 已完成");
    }

    /**
     * 汇总定义级证据：模型提供方、压缩策略、恢复扫描、审批与未实现项。
     *
     * @param agentName 智能体名称
     * @param version   版本号
     * @return 执行证据摘要
     */
    private ExecutionEvidence evidenceOf(String agentName, String version) {
        AgentSpec spec = versionStore.find(agentName, version)
                .map(published -> AgentSpecParser.parse(published.specYaml()))
                .orElse(null);
        Map<String, Object> compaction = new LinkedHashMap<>();
        // 六级压缩引擎已实现：证据如实报告引擎与级别，不再宣称未实现。
        compaction.put("engine", "PressureGatedSixLevelCompactor");
        compaction.put("maxLevel", 6);
        compaction.put("implemented", true);
        if (spec != null && spec.compaction() != null) {
            compaction.put("triggerMessages", spec.compaction().triggerMessages());
            compaction.put("keepMessages", spec.compaction().keepMessages());
            compaction.put("triggerTokens", spec.compaction().triggerTokens());
            compaction.put("keepRecentUserMessages", spec.compaction().keepRecentUserMessages());
        }
        String modelProvider = spec == null || spec.model() == null
                ? "" : String.valueOf(spec.model().provider());
        RecoveryScanScheduler scheduler = recoveryScanScheduler.getIfAvailable();
        Map<String, Object> recovery = new LinkedHashMap<>();
        recovery.put("enabled", scheduler != null);
        if (scheduler != null) {
            recovery.put("completedRounds", scheduler.completedRounds());
            recovery.put("lastFailure", scheduler.lastFailure().orElse(""));
        } else {
            recovery.put("status", RECOVERY_SCAN_UNAVAILABLE);
        }
        return new ExecutionEvidence(
                "", "", agentName, version, null, modelProvider,
                compaction, recovery,
                auditService.search(null, agentName, AuditAction.TOOL_INVOKED, null, null).size(),
                List.of(), List.of());
    }

    /** 调用请求体 —— 租户与主体由服务端签名声明覆盖，请求体字段仅作兼容占位。 */
    public record InvokeRequest(
            String agentName,
            String version,
            String sessionId,
            String input,
            String tenantId,
            String actor) {
    }

    /** 执行响应 —— 含会话状态与证据摘要。 */
    public record InvocationResponse(
            boolean success,
            String status,
            String agentName,
            String version,
            String sessionId,
            String tenant,
            String actor,
            String output,
            String error,
            String modelProvider,
            Map<String, Object> compaction,
            Map<String, Object> recoveryScan,
            List<SessionEvent> events,
            List<String> notImplemented) {

        /**
         * 构造成功响应。
         */
        static InvocationResponse succeeded(
                String agentName, String version, String sessionId, String tenant, String actor,
                String output, ExecutionEvidence evidence, List<SessionEvent> events) {
            return new InvocationResponse(true, SessionState.COMPLETED.name(),
                    agentName, version, sessionId, tenant, actor, output, "",
                    evidence.modelProvider(), evidence.compaction(), evidence.recoveryScan(),
                    events, evidence.notImplemented());
        }

        /**
         * 构造失败响应 —— 保持 {@code FAILED} 状态与可重试会话标识。
         */
        static InvocationResponse failed(
                String agentName, String version, String sessionId, String tenant, String actor,
                String error, List<SessionEvent> events) {
            return new InvocationResponse(false, SessionState.FAILED.name(),
                    agentName, version, sessionId, tenant, actor, "", error,
                    "", Map.of(), Map.of(), events, List.of());
        }
    }

    /** 会话执行证据。 */
    public record ExecutionEvidence(
            String sessionId,
            String tenant,
            String agentName,
            String version,
            SessionState state,
            String modelProvider,
            Map<String, Object> compaction,
            Map<String, Object> recoveryScan,
            long approvalAuditCount,
            List<String> notImplemented,
            List<SessionEvent> events) {
    }
}
