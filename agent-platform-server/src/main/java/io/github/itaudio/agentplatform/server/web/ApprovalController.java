package io.github.itaudio.agentplatform.server.web;

import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import java.time.Instant;
import java.util.List;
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
 * 人工审批（HITL）REST 接口。
 *
 * <p><b>为什么这个接口是 HITL 的必要条件</b>：
 * 审批门禁在代码里已经完整，但<b>没有人能碰到它</b>。
 * 一个没有入口的审批等于永远停在「待审批」——
 * 高危动作既不会被执行，也不会被明确拒绝，只是无声地卡住。
 *
 * <p><b>决定不可逆由接口形状保证</b>：
 * 本控制器只有「批准」与「拒绝」两个动作端点，
 * 没有「改判」端点 —— 要改主意必须重新申请。
 *
 * <p><b>并发决定是 409 而不是覆盖</b>：
 * 两个人同时审批时，后到者收到冲突，而不是静默改写前者的决定。
 */
@RestController
@RequestMapping("/api/v1/approvals")
public class ApprovalController {

    /** 列出待审批时的默认上限。 */
    public static final int DEFAULT_PENDING_LIMIT = 50;

    /** 审批服务。 */
    private final ApprovalService approvalService;

    /**
     * 构造控制器。
     *
     * @param approvalService 审批服务
     */
    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    /**
     * 申请人工审批。
     *
     * @param request 申请请求
     * @return 审批单（新建或既有的待审批单）
     */
    @PostMapping
    public ResponseEntity<ApprovalRequest> request(@RequestBody RequestApproval request) {
        ApprovalRequest approval = approvalService.request(new ApprovalService.RequestCommand(
                request.approvalId(),
                request.tenantId(),
                request.sessionId(),
                request.instructionId(),
                request.toolCallId(),
                request.toolId(),
                request.actionType(),
                request.requestedBy(),
                request.expiresAt(),
                request.reason()));
        return ResponseEntity.status(HttpStatus.CREATED).body(approval);
    }

    /**
     * 查询审批单。
     *
     * @param approvalId 审批单标识
     * @return 审批单；不存在时返回 404
     */
    @GetMapping("/{approvalId}")
    public ResponseEntity<ApprovalRequest> find(@PathVariable("approvalId") String approvalId) {
        return approvalService.find(approvalId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 列出待审批的审批单。
     *
     * @param limit 最多返回条数；缺省为 {@value #DEFAULT_PENDING_LIMIT}
     * @return 审批单列表
     */
    @GetMapping
    public List<ApprovalRequest> pending(
            @RequestParam(value = "limit", required = false) Integer limit) {
        return approvalService.listPending(limit == null ? DEFAULT_PENDING_LIMIT : limit);
    }

    /**
     * 批准。
     *
     * @param approvalId 审批单标识
     * @param request    决定请求
     * @return 批准后的审批单
     */
    @PostMapping("/{approvalId}/approve")
    public ApprovalRequest approve(
            @PathVariable("approvalId") String approvalId,
            @RequestBody DecisionRequest request) {
        return approvalService.approve(approvalId, request.decidedBy(), request.note());
    }

    /**
     * 拒绝。
     *
     * @param approvalId 审批单标识
     * @param request    决定请求（理由必填）
     * @return 拒绝后的审批单
     */
    @PostMapping("/{approvalId}/reject")
    public ApprovalRequest reject(
            @PathVariable("approvalId") String approvalId,
            @RequestBody DecisionRequest request) {
        return approvalService.reject(approvalId, request.decidedBy(), request.note());
    }

    /**
     * 审批申请请求。
     *
     * @param approvalId    审批单标识
     * @param tenantId      租户标识
     * @param sessionId     会话标识
     * @param instructionId 指令标识
     * @param toolCallId    调用流水标识
     * @param toolId        工具标识
     * @param actionType    动作类型；可为 {@code null}
     * @param requestedBy   请求人
     * @param expiresAt     有效期限；为 {@code null} 时取默认值
     * @param reason        申请理由
     */
    public record RequestApproval(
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
    }

    /**
     * 决定请求。
     *
     * @param decidedBy 决定人
     * @param note       说明；拒绝时必填
     */
    public record DecisionRequest(String decidedBy, String note) {
    }
}
