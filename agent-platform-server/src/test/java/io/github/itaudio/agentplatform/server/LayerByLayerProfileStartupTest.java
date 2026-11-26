package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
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
 * 逐层独立部署 profile 的端到端守护 —— 5.3。
 *
 * <p><b>为什么要单独起一个上下文</b>：
 * profile 是<b>启动期</b>决策 —— 装配哪些部署单元由它决定。
 * 在同一个上下文里切 profile 是不可能的（那是启动参数，不是运行期开关）。
 * 因此要真起一个用 {@code layer-by-layer} 装配的上下文。
 *
 * <p><b>它守护什么</b>：
 * 逐层 profile 必须<b>真的能启动</b>，且启动后平台行为与默认 profile 一致。
 * 「架构前提已就位、装配配置顺延」这句话只有在它真能起得来时才成立。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "agent-platform.deployment-profile=layer-by-layer")
@ActiveProfiles("test")
class LayerByLayerProfileStartupTest {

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
    @DisplayName("5.3 逐层 profile 能真正启动 —— 上下文加载成功且健康检查为 UP")
    void layerByLayerProfileStartsSuccessfully() {
        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);

        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody())
                .as("逐层 profile 必须能真正启动 —— 否则「逐层可部署」只是纸面承诺")
                .contains("UP");
    }

    @Test
    @DisplayName("5.3 逐层 profile 的拓扑接口报告 17 个部署单元")
    void topologyReportsSeventeenUnits() {
        ResponseEntity<String> response = rest.getForEntity(
                "/api/v1/deployment/topology", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body)
                .as("拓扑必须反映当前生效的 profile")
                .contains(DeploymentProfile.LAYER_BY_LAYER.name());
        for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
            assertThat(body)
                    .as("逐层 profile 下第 %d 层必须出现在拓扑中", layerNumber)
                    .contains("\"layer-" + layerNumber + "\"");
        }
    }

    @Test
    @DisplayName("5.3 逐层 profile 下端到端链路同样跑通 —— 行为与默认 profile 一致")
    void endToEndChainRunsUnderLayerByLayerProfile() {
        ResponseEntity<AgentVersion> published = rest.postForEntity(
                "/api/v1/agents",
                json("""
                        {"agentName":"layer-agent","version":"1.0.0","specYaml":"spec: v1",
                         "owner":"owner","actor":"owner"}"""),
                AgentVersion.class);

        assertThat(published.getStatusCode())
                .as("逐层 profile 下发布必须同样成功 —— profile 只改变部署形态，不改变行为")
                .isEqualTo(HttpStatus.CREATED);

        AgentVersion[] versions = rest.getForObject(
                "/api/v1/agents/layer-agent/versions", AgentVersion[].class);
        assertThat(versions).hasSize(1);
    }

    @Test
    @DisplayName("5.3 逐层 profile 下第 3 层与第 8 层仍以库形式嵌入")
    void embeddedLayersStayEmbeddedInLayerByLayerProfile() {
        ResponseEntity<String> response = rest.getForEntity(
                "/api/v1/deployment/topology", String.class);

        String body = response.getBody();
        assertThat(body).isNotNull();
        // 嵌入式层不独立成进程 —— 否则「逐层」会退化成 17 个只有转发代码的进程。
        assertThat(body).contains("\"embeddedLayers\":[3]");
        assertThat(body).contains("\"embeddedLayers\":[8]");
    }

    @Test
    @DisplayName("5.3 逐层 profile 下部署单元数量为 17")
    void layerByLayerProfileHasSeventeenUnits() {
        assertThat(DeploymentUnit.unitsOf(DeploymentProfile.LAYER_BY_LAYER))
                .as("逐层 profile 下 17 层各成一个部署单元")
                .hasSize(17);
    }
}
