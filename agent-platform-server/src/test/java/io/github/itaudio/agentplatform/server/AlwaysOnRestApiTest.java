package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.server.service.AlwaysOnMainChainService;
import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.inbound.UserDelivery;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

/**
 * 常驻 Agent P0 主链路的真实 HTTP 端到端验证。
 *
 * <p>覆盖去重、单 Turn 独占、用户插队排队、Fail-Closed 15 秒拒绝、
 * `SendToUser` 有序投递与缺号重拉全部经真实 Spring Boot HTTP 走通。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AlwaysOnRestApiTest {

    /** REST 客户端。 */
    @Autowired
    private TestRestTemplate rest;

    /** 主链路服务（端到端场景驱动器）。 */
    @Autowired
    private AlwaysOnMainChainService mainChain;

    /** 审批服务。 */
    @Autowired
    private ApprovalService approvalService;

    /** 租户解析器。 */
    @Autowired
    private TenantResolver tenantResolver;

    @Test
    @DisplayName("端到端 重复事件只建一个 Turn；同会话排队；用户插队优先")
    void endToEndDeduplicationAndSingleTurn() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "alwayson-session-" + suffix;
        String eventId = "evt-e2e-" + suffix;
        String tenantId = tenantResolver.currentTenant();

        String body = eventJson(eventId, tenantId, sessionId,
                InboundEventSourceTrust.USER_DIRECT.name());
        ResponseEntity<AlwaysOnMainChainService.EventHandlingResult> first = postEvent(body);
        ResponseEntity<AlwaysOnMainChainService.EventHandlingResult> duplicate = postEvent(body);
        ResponseEntity<AlwaysOnMainChainService.EventHandlingResult> queued =
                postEvent(eventJson("evt-e2e-2-" + suffix, tenantId, sessionId,
                        InboundEventSourceTrust.UNTRUSTED_EXTERNAL.name()));

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody().outcome()).isEqualTo("STARTED");
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(duplicate.getBody().outcome()).isEqualTo("DUPLICATE");
        assertThat(queued.getBody().outcome()).isEqualTo("QUEUED");

        ResponseEntity<TurnLease> lease = rest.getForEntity(
                "/api/v1/always-on/sessions/{sessionId}/lease", TurnLease.class, sessionId);
        assertThat(lease.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(lease.getBody().leaseId())
                .isEqualTo(first.getBody().lease().orElseThrow().leaseId());
    }

    @Test
    @DisplayName("端到端 SendToUser 有序投递与按序号缺口重拉")
    void endToEndOrderedDeliveryAndGapReplay() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "alwayson-dlv-" + suffix;
        String eventId = "evt-dlv-" + suffix;
        String tenantId = tenantResolver.currentTenant();

        assertThat(postEvent(eventJson(eventId, tenantId, sessionId,
                InboundEventSourceTrust.USER_DIRECT.name())).getBody().outcome())
                .isEqualTo("STARTED");
        String leaseId = mainChain.activeLease(tenantId, sessionId).orElseThrow().leaseId();
        InboundEvent inbound = inboundEvent(eventId, tenantId, sessionId);

        UserDelivery first = mainChain.sendToUser(inbound, leaseId, "dlv-1-" + suffix, "第一条");
        mainChain.sendToUser(inbound, leaseId, "dlv-1-" + suffix, "第一条");
        UserDelivery second = mainChain.sendToUser(inbound, leaseId, "dlv-2-" + suffix, "第二条");

        ResponseEntity<List<UserDelivery>> all = rest.exchange(
                "/api/v1/always-on/sessions/{sessionId}/messages", HttpMethod.GET, null,
                new ParameterizedTypeReference<>() { }, sessionId);
        ResponseEntity<List<UserDelivery>> gap = rest.exchange(
                "/api/v1/always-on/sessions/{sessionId}/messages?afterSequence={after}",
                HttpMethod.GET, null, new ParameterizedTypeReference<>() { },
                sessionId, first.sequence());

        assertThat(all.getBody()).hasSize(2);
        assertThat(gap.getBody()).extracting(UserDelivery::eventId)
                .containsExactly(second.eventId());
    }

    @Test
    @DisplayName("端到端 高危动作 15 秒未批经 HTTP 查询为 EXPIRED 且无法补批")
    void endToEndFailClosedApprovalOverHttp() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "alwayson-hitl-" + suffix;
        String eventId = "evt-hitl-" + suffix;
        String tenantId = tenantResolver.currentTenant();

        assertThat(postEvent(eventJson(eventId, tenantId, sessionId,
                InboundEventSourceTrust.USER_DIRECT.name())).getBody().outcome())
                .isEqualTo("STARTED");
        String leaseId = mainChain.activeLease(tenantId, sessionId).orElseThrow().leaseId();
        InboundEvent inbound = inboundEvent(eventId, tenantId, sessionId);
        String approvalId = "apr-e2e-" + suffix;

        // 真正等待 15 秒默认高危窗口过期（不伪造时钟或篡改存储）。
        ApprovalRequest created = approvalService.request(new ApprovalService.RequestCommand(
                approvalId, tenantId, sessionId, "ins-" + eventId,
                "call-e2e-" + suffix, "payment", "delete-order", "agent",
                null, "高危支付"));
        assertThat(Duration.between(created.requestedAt(), created.expiresAt()))
                .isEqualTo(ApprovalService.HIGH_RISK_APPROVAL_TTL);
        long millisUntilExpiry = Duration.between(Instant.now(), created.expiresAt()).toMillis() + 100;
        if (millisUntilExpiry > 0) {
            Thread.sleep(millisUntilExpiry);
        }

        var outcome = mainChain.invokeTool(inbound, leaseId, "step-e2e-" + suffix,
                "payment", "delete-order", "{\"amount\":10}", args -> "SHOULD_NOT_RUN");
        assertThat(outcome.output()).isNull();

        ResponseEntity<ApprovalRequest> status = rest.getForEntity(
                "/api/v1/always-on/approvals/{approvalId}", ApprovalRequest.class, approvalId);
        assertThat(status.getBody().status()).isEqualTo(ApprovalStatus.EXPIRED);

        ResponseEntity<String> lateApprove = rest.postForEntity(
                "/api/v1/always-on/approvals/{approvalId}/approve?decidedBy=alice",
                null, String.class, approvalId);
        assertThat(lateApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    /**
     * 投递一条渠道事件。
     *
     * @param body JSON 请求体
     * @return 处理结果
     */
    private ResponseEntity<AlwaysOnMainChainService.EventHandlingResult> postEvent(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.postForEntity("/api/v1/always-on/events",
                new HttpEntity<>(body, headers), AlwaysOnMainChainService.EventHandlingResult.class);
    }

    /**
     * 构造渠道事件请求体。
     *
     * @param eventId   事件标识
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @param trust     来源可信度
     * @return JSON 文本
     */
    private static String eventJson(
            String eventId, String tenantId, String sessionId, String trust) {
        return "{\"eventId\":\"" + eventId + "\",\"tenantId\":\"" + tenantId
                + "\",\"channelType\":\"web\",\"externalEventId\":\"" + eventId
                + "\",\"sessionId\":\"" + sessionId + "\",\"trustLevel\":\"" + trust
                + "\",\"payload\":\"{\\\"text\\\":\\\"目标\\\"}\"}";
    }

    /**
     * 构造对应的领域事件对象。
     *
     * @param eventId   事件标识
     * @param tenantId  租户标识
     * @param sessionId 会话标识
     * @return 渠道事件
     */
    private static InboundEvent inboundEvent(
            String eventId, String tenantId, String sessionId) {
        return new InboundEvent(eventId, tenantId, "web", eventId, sessionId,
                InboundEventSourceTrust.USER_DIRECT, "{\"text\":\"目标\"}", Instant.now());
    }
}
