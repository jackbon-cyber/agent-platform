package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.AlwaysOnMainChainService;
import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 常驻 Agent P0 主链路 REST 入口。
 *
 * <p>HTTP 只是渠道之一；`SendToUser` 才是唯一对外出口，
 * 本控制器的读取端点同样从有序投递表读取，避免响应体绕开出口。
 */
@RestController
@RequestMapping("/api/v1/always-on")
public class AlwaysOnController {

    /** 单次拉取的最大消息数。 */
    public static final int DEFAULT_MESSAGE_LIMIT = 100;

    /** 主链路服务。 */
    private final AlwaysOnMainChainService mainChain;

    /** 审批服务。 */
    private final ApprovalService approvalService;

    /** 租户解析器。 */
    private final TenantResolver tenantResolver;

    /**
     * 构造控制器。
     *
     * @param mainChain      主链路服务
     * @param approvalService 审批服务
     * @param tenantResolver 租户解析器
     */
    public AlwaysOnController(
            AlwaysOnMainChainService mainChain, ApprovalService approvalService,
            TenantResolver tenantResolver) {
        this.mainChain = mainChain;
        this.approvalService = approvalService;
        this.tenantResolver = tenantResolver;
    }

    /**
     * 投递一条渠道事件。
     *
     * @param request 渠道事件请求
     * @return 去重与租约结果；重复投递返回既有事件而不新建 Turn
     */
    @PostMapping("/events")
    public ResponseEntity<AlwaysOnMainChainService.EventHandlingResult> submitEvent(
            @RequestBody SubmitEventRequest request) {
        InboundEvent event = new InboundEvent(
                request.eventId(),
                request.tenantId(),
                request.channelType(),
                request.externalEventId(),
                request.sessionId(),
                request.trustLevel(),
                request.payload(),
                request.receivedAt() == null ? Instant.now() : request.receivedAt());
        AlwaysOnMainChainService.EventHandlingResult result = mainChain.handleEvent(event);
        return ResponseEntity.status(
                result.outcome().equals("DUPLICATE") ? HttpStatus.OK : HttpStatus.CREATED)
                .body(result);
    }

    /**
     * 按序号缺口拉取对外投递，供客户端恢复与重放。
     *
     * @param sessionId     会话标识
     * @param afterSequence 已见最大序号
     * @param limit         单次上限
     * @return 有序投递列表
     */
    @GetMapping("/sessions/{sessionId}/messages")
    public List<UserDelivery> messages(
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "0") long afterSequence,
            @RequestParam(defaultValue = "100") int limit) {
        int safeLimit = limit <= 0 ? DEFAULT_MESSAGE_LIMIT : Math.min(limit, DEFAULT_MESSAGE_LIMIT);
        // 租户由服务端上下文强制注入，不信任客户端传入的 tenantId。
        return mainChain.messages(currentTenant(), sessionId, afterSequence, safeLimit);
    }

    /**
     * 查询会话当前活跃租约。
     *
     * @param sessionId 会话标识
     * @return 活跃租约；不存在时 404
     */
    @GetMapping("/sessions/{sessionId}/lease")
    public ResponseEntity<TurnLease> activeLease(@PathVariable String sessionId) {
        Optional<TurnLease> lease = mainChain.activeLease(currentTenant(), sessionId);
        return lease.map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 查询一条审批单的实时状态（含 Fail-Closed 超时计算）。
     *
     * @param approvalId 审批单标识
     * @return 审批单；不存在时 404
     */
    @GetMapping("/approvals/{approvalId}")
    public ResponseEntity<ApprovalRequest> approval(@PathVariable String approvalId) {
        return approvalService.find(approvalId).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 批准高危动作。
     *
     * @param approvalId 审批单标识
     * @param decidedBy  决定人
     * @return 批准后的审批单；已超时返回 409
     */
    @PostMapping("/approvals/{approvalId}/approve")
    public ResponseEntity<ApprovalRequest> approve(
            @PathVariable String approvalId, @RequestParam String decidedBy) {
        return ResponseEntity.ok(approvalService.approve(approvalId, decidedBy, "人工批准"));
    }

    /**
     * 拒绝高危动作。
     *
     * @param approvalId 审批单标识
     * @param decidedBy  决定人
     * @param note       拒绝理由
     * @return 拒绝后的审批单；已超时返回 409
     */
    @PostMapping("/approvals/{approvalId}/reject")
    public ResponseEntity<ApprovalRequest> reject(
            @PathVariable String approvalId, @RequestParam String decidedBy,
            @RequestParam String note) {
        return ResponseEntity.ok(approvalService.reject(approvalId, decidedBy, note));
    }

    /**
     * 计算当前租户标识。
     *
     * @return 租户标识
     */
    private String currentTenant() {
        // 与平台其它端点一致：租户从服务端上下文解析，不信任客户端传入值。
        return tenantResolver.currentTenant();
    }

    /** 渠道事件请求体。 */
    public record SubmitEventRequest(
            String eventId,
            String tenantId,
            String channelType,
            String externalEventId,
            String sessionId,
            InboundEventSourceTrust trustLevel,
            String payload,
            Instant receivedAt) {
    }
}
