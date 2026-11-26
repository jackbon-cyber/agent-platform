package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.CredentialMetadata;
import io.github.itaudio.agentplatform.spi.governance.SessionEvent;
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
 * 平台 REST API 的端到端验证。
 *
 * <p><b>真起 Spring 上下文</b>：不是 mock 控制器 ——
 * 真实启动应用，经真实 HTTP 端口调用，断言真实响应。
 * 这条要求（9.11 的「最小示例工程引入后可直接启动」的前置条件）
 * 靠它来保证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PlatformRestApiTest {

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

    @Test
    @DisplayName("9.4 发布 → 查版本 → 回滚的完整 REST 流程")
    void publishListAndRollbackOverRest() {
        ResponseEntity<AgentVersion> published = rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"rest-agent","version":"1.0.0","specYaml":"spec: v1",
                         "owner":"owner","actor":"owner"}"""),
                AgentVersion.class);
        assertThat(published.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(published.getBody()).isNotNull();
        assertThat(published.getBody().version()).isEqualTo("1.0.0");

        rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"rest-agent","version":"1.1.0","specYaml":"spec: v2",
                         "owner":"owner","actor":"owner"}"""),
                AgentVersion.class);

        AgentVersion[] versions = rest.getForObject(
                "/api/v1/agents/rest-agent/versions", AgentVersion[].class);
        assertThat(versions).hasSize(2);

        ResponseEntity<AgentVersion> rolledBack = rest.exchange(
                "/api/v1/agents/rest-agent/rollback",
                HttpMethod.POST,
                json("""
                        {"version":"1.0.0","actor":"ops"}"""),
                AgentVersion.class);
        assertThat(rolledBack.getStatusCode()).isEqualTo(HttpStatus.OK);

        AgentVersion current = rest.getForObject(
                "/api/v1/agents/rest-agent/current", AgentVersion.class);
        assertThat(current.version()).isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("9.5 共享授权经 REST 生效")
    void sharingOverRest() {
        rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"shared-agent","version":"1.0.0","specYaml":"spec: v1",
                         "owner":"owner","actor":"owner"}"""),
                AgentVersion.class);

        ResponseEntity<Void> share = rest.exchange(
                "/api/v1/agents/shared-agent/shares",
                HttpMethod.POST,
                json("""
                        {"version":"1.0.0","grantee":"peer","actor":"owner"}"""),
                Void.class);
        assertThat(share.getStatusCode()).isEqualTo(HttpStatus.OK);

        String[] visible = rest.getForObject(
                "/api/v1/agents/visible?subject=peer", String[].class);
        assertThat(visible).contains("shared-agent");
    }

    @Test
    @DisplayName("9.6 会话创建 → 续用 → 事件查询 → 终止的完整 REST 流程")
    void sessionLifecycleOverRest() {
        AgentVersion[] unused = new AgentVersion[0];
        assertThat(unused).isEmpty();

        ResponseEntity<io.github.itaudio.agentplatform.spi.governance.AgentSession> created =
                rest.postForEntity(
                        "/api/v1/sessions",
                        json("""
                                {"agentName":"agent","version":"1.0.0","userId":"u1"}"""),
                        io.github.itaudio.agentplatform.spi.governance.AgentSession.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String sessionId = created.getBody().sessionId();

        rest.postForEntity("/api/v1/sessions/" + sessionId + "/resume", null, Void.class);

        SessionEvent[] events = rest.getForObject(
                "/api/v1/sessions/" + sessionId + "/events", SessionEvent[].class);
        assertThat(events).isNotEmpty();

        rest.postForEntity("/api/v1/sessions/" + sessionId + "/terminate", null, Void.class);

        ResponseEntity<String> rejected = rest.exchange(
                "/api/v1/sessions/" + sessionId + "/resume", HttpMethod.POST, null, String.class);
        assertThat(rejected.getStatusCode())
                .as("终止后拒绝新输入")
                .isEqualTo(HttpStatus.CONFLICT);
        assertThat(rejected.getBody())
                .as("错误可区分")
                .contains("SESSION_TERMINATED");
    }

    @Test
    @DisplayName("9.8 凭据登记与查询经 REST，查询不返回明文")
    void credentialStoreAndQueryOverRest() {
        String plaintext = "sk-rest-secret-0123456789abcdef";

        ResponseEntity<CredentialMetadata> stored = rest.postForEntity(
                "/api/v1/credentials",
                json("""
                        {"name":"rest-key","plaintext":"%s","type":"model-key","actor":"ops"}"""
                        .formatted(plaintext)),
                CredentialMetadata.class);
        assertThat(stored.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(stored.getBody().name()).isEqualTo("rest-key");

        ResponseEntity<String> queried = rest.getForEntity(
                "/api/v1/credentials/rest-key", String.class);
        assertThat(queried.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(queried.getBody())
                .as("查询不返回明文")
                .doesNotContain(plaintext)
                .doesNotContain("sk-rest-secret");
    }

    @Test
    @DisplayName("9.9 审计经 REST 可检索")
    void auditSearchOverRest() {
        rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"audit-agent","version":"1.0.0","specYaml":"spec: v1",
                         "owner":"owner","actor":"publisher"}"""),
                AgentVersion.class);

        AuditEvent[] events = rest.getForObject(
                "/api/v1/audit?actor=publisher", AuditEvent[].class);

        assertThat(events).isNotEmpty();
        assertThat(events[0].actor()).isEqualTo("publisher");
    }

    @Test
    @DisplayName("9.1 Actuator 端点可用")
    void actuatorEndpointIsAvailable() {
        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("UP");
    }
}
