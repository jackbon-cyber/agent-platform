package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

/**
 * 部署拓扑接口的端到端验证。
 *
 * <p><b>为什么要真起 Spring 上下文</b>：
 * 「配置里的 profile 有没有真的生效」这个问题，
 * 只有经过真实的属性绑定 → profile 解析 → 接口输出才能回答。
 * 直接调用 profile 解析函数验证的是逻辑，而���是「配置是否接上了」。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class DeploymentTopologyTest {

    /** REST 客户端。 */
    @Autowired
    private TestRestTemplate rest;

    @Test
    @DisplayName("部署拓扑 接口返回当前生效的 profile 与四个部署单元")
    void topologyEndpointReportsActiveProfile() {
        ResponseEntity<String> response = rest.getForEntity("/api/v1/deployment/topology", String.class);

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        String body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body).contains("\"profile\":\"" + DeploymentProfile.DEFAULT.name() + "\"");
        assertThat(body).contains(DeploymentUnit.GATEWAY);
        assertThat(body).contains(DeploymentUnit.AGENT_RUNTIME);
        assertThat(body).contains(DeploymentUnit.PLATFORM_SUPPORT);
        assertThat(body).contains(DeploymentUnit.KNOWLEDGE_MEMORY);
    }

    @Test
    @DisplayName("部署拓扑 接口给出完整的层到部署单元映射")
    void topologyEndpointReportsCompleteLayerMapping() {
        ResponseEntity<String> response = rest.getForEntity("/api/v1/deployment/topology", String.class);

        String body = response.getBody();
        assertThat(body).isNotNull();
        // 17 层全部出现在映射里 —— 少一层就意味着某个能力在部署时无处安放。
        for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
            assertThat(body).contains("\"" + layerNumber + "\"");
        }
    }
}
