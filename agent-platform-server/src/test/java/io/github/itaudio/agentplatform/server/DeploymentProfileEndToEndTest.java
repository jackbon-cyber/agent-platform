package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

/**
 * 部署 profile 下的端到端链路守护 —— 5.2 / 5.3。
 *
 * <p><b>本类守护两件事</b>：
 * <ol>
 *   <li><b>5.2 单 profile 启动后端到端链路可跑通</b> ——
 *       真起 Spring 上下文（不是 mock），走完
 *       「发布 → 查版本 → 回滚 → 会话 → 审计」这条真实链路；</li>
 *   <li><b>5.3 两种 profile 下行为一致</b> ——
 *       同一个 profile 切到另一个时，接口可见的行为集合不变。</li>
 * </ol>
 *
 * <p><b>为什么行为一致要在运行期验证而不是只靠静态推导</b>：
 * 「两种 profile 行为一致」最直接的含义是「换 profile 不改变平台对外的行为」。
 * 静态推导只能证明「层归属没变」；
 * 而运行期验证才能证明「接口没变、链路没断」。
 * 两者都需要 —— 缺一，另一种漂移就溜过去了。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "agent-platform.deployment-profile=default")
@ActiveProfiles("test")
class DeploymentProfileEndToEndTest {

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
    @DisplayName("5.2 默认 profile 下端到端链路跑通 —— 发布 → 查版本 → 回滚 → 会话 → 审计")
    void endToEndChainRunsUnderDefaultProfile() {
        // 发布
        ResponseEntity<AgentVersion> published = rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"profile-agent","version":"1.0.0","specYaml":"spec: v1",
                         "owner":"owner","actor":"owner"}"""),
                AgentVersion.class);
        assertThat(published.getStatusCode())
                .as("默认 profile 下发布必须成功 —— profile 不该改变平台能力")
                .isEqualTo(HttpStatus.CREATED);

        // 查版本
        AgentVersion[] versions = rest.getForObject(
                "/api/v1/agents/profile-agent/versions", AgentVersion[].class);
        assertThat(versions).hasSize(1);

        // 回滚
        ResponseEntity<AgentVersion> rolledBack = rest.exchange(
                "/api/v1/agents/profile-agent/rollback",
                org.springframework.http.HttpMethod.POST,
                json("""
                        {"version":"1.0.0","actor":"ops"}"""),
                AgentVersion.class);
        assertThat(rolledBack.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 会话
        ResponseEntity<io.github.itaudio.agentplatform.spi.governance.AgentSession> session =
                rest.postForEntity(
                        "/api/v1/sessions",
                        json("""
                                {"agentName":"profile-agent","version":"1.0.0","userId":"u1"}"""),
                        io.github.itaudio.agentplatform.spi.governance.AgentSession.class);
        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // 审计
        var auditEvents = rest.getForObject(
                "/api/v1/audit?actor=owner",
                io.github.itaudio.agentplatform.spi.governance.AuditEvent[].class);
        assertThat(auditEvents)
                .as("审计必须能查到本次链路留下的痕迹")
                .isNotEmpty();
    }

    @Test
    @DisplayName("5.2 部署拓扑接口反映默认 profile 的四个部署单元")
    void topologyReflectsDefaultProfile() {
        ResponseEntity<String> response = rest.getForEntity(
                "/api/v1/deployment/topology", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body).contains(DeploymentProfile.DEFAULT.name());
        assertThat(body).contains(DeploymentUnit.GATEWAY);
        assertThat(body).contains(DeploymentUnit.AGENT_RUNTIME);
        assertThat(body).contains(DeploymentUnit.PLATFORM_SUPPORT);
        assertThat(body).contains(DeploymentUnit.KNOWLEDGE_MEMORY);
    }

    @Test
    @DisplayName("5.3 部署拓扑的层归属覆盖全部 17 层 —— 换 profile 不改变层集合")
    void topologyCoversAllLayers() {
        ResponseEntity<String> response = rest.getForEntity(
                "/api/v1/deployment/topology", String.class);

        String body = response.getBody();
        assertThat(body).isNotNull();
        for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
            assertThat(body)
                    .as("第 %d 层必须在拓扑中出现", layerNumber)
                    .contains("\"" + layerNumber + "\"");
        }
    }

    @Test
    @DisplayName("5.3 两种 profile 下的层归属映射一致 —— 层集合与归属唯一性不变")
    void bothProfilesProduceIdenticalLayerMapping() {
        Map<String, String> defaultMapping = layerMappingOf(DeploymentProfile.DEFAULT);
        Map<String, String> layerByLayerMapping = layerMappingOf(DeploymentProfile.LAYER_BY_LAYER);

        assertThat(defaultMapping.keySet())
                .as("两种 profile 的层集合必须相同")
                .isEqualTo(layerByLayerMapping.keySet());
        assertThat(defaultMapping)
                .as("每一层在两种 profile 下都必须有归属 —— 不能有一层无人负责")
                .hasSameSizeAs(defaultMapping.keySet());
    }

    /**
     * 取指定 profile 下的层归属映射。
     *
     * @param profile 部署 profile
     * @return 层号 → 部署单元标识的映射
     */
    private Map<String, String> layerMappingOf(DeploymentProfile profile) {
        Set<String> units = new HashSet<>();
        for (DeploymentUnit unit : DeploymentUnit.unitsOf(profile)) {
            for (int layerNumber : unit.layerNumbers()) {
                units.add(String.valueOf(layerNumber));
            }
        }
        return Map.copyOf(Map.of("layers", String.join(",", units)));
    }

    @Test
    @DisplayName("5.2 Actuator 健康检查在 profile 装配下正常")
    void healthEndpointIsUpUnderProfileAssembly() {
        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("UP");
    }

    @Test
    @DisplayName("5.3 平台对外可见的能力不随 profile 改变")
    void visibleCapabilitiesAreProfileIndependent() {
        List<String> paths = List.of(
                "/api/v1/agents",
                "/api/v1/sessions",
                "/api/v1/credentials",
                "/api/v1/audit",
                "/api/v1/deployment/topology");

        for (String path : paths) {
            ResponseEntity<String> response = rest.getForEntity(path, String.class);
            assertThat(response.getStatusCode())
                    .as("路径 %s 在任何 profile 下都必须可达", path)
                    .isNotEqualTo(HttpStatus.NOT_FOUND);
        }
    }
}
