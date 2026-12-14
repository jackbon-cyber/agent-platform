package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.guardrails.ApprovalRequest;
import io.github.itaudio.agentplatform.spi.guardrails.ApprovalStatus;
import io.github.itaudio.agentplatform.spi.guardrails.ToolRiskLevel;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

/**
 * 人工审批 REST 接口的端到端验证。
 *
 * <p><b>它证明的是什么</b>：审批不只是「代码里有」，而是<b>人能真的介入</b> ——
 * 申请、查询、批准、拒绝都经真实 HTTP 走通，
 * 且并发与重复决定被正确拒绝。
 *
 * <p><b>为什么每条用例的标识都带随机后缀</b>：
 * 同一 Spring 上下文内的内存存储跨用例共享，
 * 固定标识会让用例之间互相污染（前一条留下的待审批单挡住后一条）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApprovalRestApiTest {

    /** REST 客户端。 */
    @Autowired
    private TestRestTemplate rest;

    /**
     * 构造 JSON 请求体。
     *
     * @param json JSON 文本
     * @return 请求实体
     */
    private static HttpEntity<String> json(String json) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(json, headers);
    }

    /**
     * 生成一次唯一的审批场景标识。
     *
     * @return 随机后缀
     */
    private static String uniqueSuffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * 申请一张审批单。
     *
     * @param suffix   场景后缀
     * @param toolId   工具标识
     * @return 申请到的审批单
     */
    private ApprovalRequest requestApproval(String suffix, String toolId) {
        ResponseEntity<ApprovalRequest> created = rest.postForEntity(
                "/api/v1/approvals",
                json("""
                        {"approvalId":"ap-%SUFFIX%","tenantId":"default","sessionId":"s-%SUFFIX%",
                         "instructionId":"i-%SUFFIX%","toolCallId":"tc-%SUFFIX%","toolId":"%TOOL%",
                         "actionType":"delete","requestedBy":"agent-runtime",
                         "reason":"需要删除生产订单"}"""
                        .replace("%SUFFIX%", suffix)
                        .replace("%TOOL%", toolId)),
                ApprovalRequest.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        return created.getBody();
    }

    @Test
    @DisplayName("申请 → 查询 → 批准：审批经 REST 走通")
    void requestAndApproveOverRest() {
        String suffix = uniqueSuffix();
        ApprovalRequest created = requestApproval(suffix, "order:delete");

        // 风险级别由规则判定，不由调用方声明：删除属高危。
        assertThat(created.status()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(created.riskLevel()).isEqualTo(ToolRiskLevel.HIGH_RISK);

        ApprovalRequest found = rest.getForObject(
                "/api/v1/approvals/" + created.approvalId(), ApprovalRequest.class);
        assertThat(found.approvalId()).isEqualTo(created.approvalId());

        ResponseEntity<ApprovalRequest> approved = rest.exchange(
                "/api/v1/approvals/" + created.approvalId() + "/approve",
                HttpMethod.POST,
                json("""
                        {"decidedBy":"ops-1","note":"已核对订单"}"""),
                ApprovalRequest.class);
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).isNotNull();
        assertThat(approved.getBody().status()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approved.getBody().decidedBy()).isEqualTo("ops-1");
    }

    @Test
    @DisplayName("拒绝必须说明理由，且决定不可改判")
    void rejectIsIrreversibleAndRequiresReason() {
        String suffix = uniqueSuffix();
        ApprovalRequest created = requestApproval(suffix, "order:refund");

        ResponseEntity<Void> withoutReason = rest.exchange(
                "/api/v1/approvals/" + created.approvalId() + "/reject",
                HttpMethod.POST,
                json("""
                        {"decidedBy":"ops-1"}"""),
                Void.class);
        assertThat(withoutReason.getStatusCode())
                .as("没有理由的拒绝无法让申请人改进，也无法让审计回答为什么没做")
                .isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<ApprovalRequest> rejected = rest.exchange(
                "/api/v1/approvals/" + created.approvalId() + "/reject",
                HttpMethod.POST,
                json("""
                        {"decidedBy":"ops-1","note":"订单还在有效期内"}"""),
                ApprovalRequest.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rejected.getBody().status()).isEqualTo(ApprovalStatus.REJECTED);

        // 改判必须失败：可改判的审批等于没有审批。
        ResponseEntity<Void> secondDecision = rest.exchange(
                "/api/v1/approvals/" + created.approvalId() + "/approve",
                HttpMethod.POST,
                json("""
                        {"decidedBy":"ops-2","note":"我还是批准吧"}"""),
                Void.class);
        assertThat(secondDecision.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("同一调用重复申请不会产生第二张待审批单")
    void duplicateRequestReturnsExistingPending() {
        String suffix = uniqueSuffix();
        ApprovalRequest first = requestApproval(suffix, "order:delete");

        // 同一个 toolCallId，但换一个审批单标识再申请一次。
        ResponseEntity<ApprovalRequest> second = rest.postForEntity(
                "/api/v1/approvals",
                json("""
                        {"approvalId":"ap-second-%SUFFIX%","tenantId":"default","sessionId":"s-%SUFFIX%",
                         "instructionId":"i-%SUFFIX%","toolCallId":"tc-%SUFFIX%","toolId":"order:delete",
                         "actionType":"delete","requestedBy":"agent-runtime","reason":"再次申请"}"""
                        .replace("%SUFFIX%", suffix)),
                ApprovalRequest.class);
        assertThat(second.getBody()).isNotNull();
        assertThat(second.getBody().approvalId())
                .as("两张互相矛盾的待审批单会让执行方无法判断该信哪一张")
                .isEqualTo(first.approvalId());
    }

    @Test
    @DisplayName("不存在的审批单返回 404")
    void unknownApprovalIsNotFound() {
        ResponseEntity<String> missing = rest.getForEntity(
                "/api/v1/approvals/ap-does-not-exist", String.class);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("待审批清单只含未决定且未过期的单")
    void pendingListExcludesDecided() {
        String suffix = uniqueSuffix();
        ApprovalRequest created = requestApproval(suffix, "order:delete");

        ApprovalRequest[] before = rest.getForObject(
                "/api/v1/approvals?limit=200", ApprovalRequest[].class);
        assertThat(before).extracting(ApprovalRequest::approvalId)
                .contains(created.approvalId());

        rest.exchange(
                "/api/v1/approvals/" + created.approvalId() + "/approve",
                HttpMethod.POST,
                json("""
                        {"decidedBy":"ops-1","note":"ok"}"""),
                ApprovalRequest.class);

        ApprovalRequest[] after = rest.getForObject(
                "/api/v1/approvals?limit=200", ApprovalRequest[].class);
        assertThat(after).extracting(ApprovalRequest::approvalId)
                .doesNotContain(created.approvalId());
    }
}
