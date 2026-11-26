package io.github.itaudio.agentplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 脚手架配置契约的测试。
 *
 * <p>覆盖：读取正确、缺失即失败、未知字段即失败、豁免字段的缺省语义。
 */
class ScaffoldConfigTest {

    /**
     * 读取测试资源中的示例配置。
     *
     * @return 配置 JSON 文本
     * @throws IOException 资源读取失败时抛出
     */
    private static String sampleJson() throws IOException {
        try (var stream = ScaffoldConfigTest.class
                .getResourceAsStream("/sample-config.json")) {
            assertThat(stream).as("示例配置资源必须存在").isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("示例配置能被读出且各字段取值正确")
    void sampleConfigIsParsedIntoTheExpectedFields() throws IOException {
        ScaffoldConfig config = ScaffoldConfigLoader.parse(sampleJson());

        assertThat(config.organization().name()).isEqualTo("边检科技");
        assertThat(config.organization().shortName()).isEqualTo("bjkj");
        assertThat(config.organization().domain()).isEqualTo("io.github.itaudio");
        assertThat(config.organization().product()).isEqualTo("agent");

        assertThat(config.coordinates().groupId()).isEqualTo("io.github.itaudio");
        assertThat(config.coordinates().artifactIdPrefix()).isEqualTo("agent-platform");
        assertThat(config.coordinates().version()).isEqualTo("1.0.0-SNAPSHOT");
        assertThat(config.coordinates().packageRoot()).isEqualTo("io.github.itaudio");

        assertThat(config.nexus().url())
                .isEqualTo("https://nexus.internal/repository/maven-releases/");
        assertThat(config.nexus().snapshotUrl())
                .isEqualTo("https://nexus.internal/repository/maven-snapshots/");
        assertThat(config.nexus().serverId()).isEqualTo("nexus-internal");
        assertThat(config.nexus().nexusEnabled()).isTrue();

        assertThat(config.platform().baseUrl()).isEqualTo("https://agent-platform.internal");
        assertThat(config.platform().defaultModel()).isEqualTo("qwen3-max");
        assertThat(config.platform().effectiveTenant()).isEqualTo("default");
        assertThat(config.platform().tokenEnv()).isEqualTo("AGENT_PLATFORM_TOKEN");

        assertThat(config.observability().otlpEndpoint()).isEqualTo("http://otel-collector:4317");
        assertThat(config.observability().serviceName()).isEqualTo("agent-platform");
        assertThat(config.observability().effectiveSampleRatio()).isEqualTo(1.0d);

        assertThat(config.capabilities()).containsExactly(
                "memory.shortterm",
                "memory.working",
                "rag.generic",
                "sandbox",
                "skills",
                "mcp.client",
                "tracing",
                "permission");
    }

    @Test
    @DisplayName("三条读取路径（文件 / 文本 / 字节）产出完全相同的结果")
    void theThreeReadPathsProduceIdenticalResults() throws IOException {
        String json = sampleJson();
        Path tempFile = Files.createTempFile("scaffold-config", ".json");
        try {
            Files.writeString(tempFile, json, StandardCharsets.UTF_8);

            ScaffoldConfig fromFile = ScaffoldConfigLoader.load(tempFile);
            ScaffoldConfig fromText = ScaffoldConfigLoader.parse(json);
            ScaffoldConfig fromBytes = ScaffoldConfigLoader.parse(json.getBytes(StandardCharsets.UTF_8));

            assertThat(fromFile).isEqualTo(fromText);
            assertThat(fromFile).isEqualTo(fromBytes);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    @DisplayName("缺失必填项时抛异常并逐项指出缺失的字段（不得取默认值）")
    void missingRequiredFieldIsRejectedAndNamed() {
        String json = """
                {
                  "organization": {"name": "边检科技", "shortName": "bjkj",
                                   "domain": "io.github.itaudio", "product": "agent"},
                  "coordinates": {"artifactIdPrefix": "agent-platform",
                                  "version": "1.0.0-SNAPSHOT", "packageRoot": "io.github.itaudio"},
                  "nexus": {"enabled": true, "url": "https://nexus.internal/",
                            "snapshotUrl": "https://nexus.internal/snap/", "serverId": "nexus-internal"},
                  "platform": {"baseUrl": "https://agent-platform.internal",
                               "defaultModel": "qwen3-max", "tokenEnv": "AGENT_PLATFORM_TOKEN"},
                  "observability": {"otlpEndpoint": "http://otel:4317", "serviceName": "agent-platform"}
                }
                """;

        assertThatThrownBy(() -> ScaffoldConfigLoader.parse(json))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("coordinates.groupId")
                .hasMessageContaining("不能为空");
    }

    @Test
    @DisplayName("缺失整个段落时报出该段落名")
    void missingSectionIsRejectedAndNamed() {
        String json = """
                {
                  "organization": {"name": "边检科技", "shortName": "bjkj",
                                   "domain": "io.github.itaudio", "product": "agent"},
                  "coordinates": {"groupId": "io.github.itaudio", "artifactIdPrefix": "agent-platform",
                                  "version": "1.0.0-SNAPSHOT", "packageRoot": "io.github.itaudio"}
                }
                """;

        assertThatThrownBy(() -> ScaffoldConfigLoader.parse(json))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("nexus")
                .hasMessageContaining("platform")
                .hasMessageContaining("observability");
    }

    @Test
    @DisplayName("配置含未知字段时失败并指出字段名（不得静默忽略）")
    void unknownFieldIsRejectedAndNamed() {
        String json = """
                {
                  "organization": {"name": "边检科技", "shortName": "bjkj",
                                   "domain": "io.github.itaudio", "product": "agent"},
                  "coordinates": {"groupId": "io.github.itaudio", "artifactIdPrefix": "agent-platform",
                                  "version": "1.0.0-SNAPSHOT", "packageRoot": "io.github.itaudio"},
                  "nexus": {"enabled": true, "url": "https://nexus.internal/",
                            "snapshotUrl": "https://nexus.internal/snap/", "serverId": "nexus-internal"},
                  "platform": {"baseUrl": "https://agent-platform.internal",
                               "defaultModel": "qwen3-max", "tokenEnv": "AGENT_PLATFORM_TOKEN"},
                  "observability": {"otlpEndpoint": "http://otel:4317", "serviceName": "agent-platform"},
                  "nexsus": {"typo": true}
                }
                """;

        assertThatThrownBy(() -> ScaffoldConfigLoader.parse(json))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("nexsus");
    }

    @Test
    @DisplayName("配置文件不存在时报出可定位的路径")
    void missingFileIsRejectedWithPath() {
        Path absent = Path.of("target", "no-such-config.json");

        assertThatThrownBy(() -> ScaffoldConfigLoader.load(absent))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("配置文件不存在")
                .hasMessageContaining("no-such-config.json");
    }

    @Test
    @DisplayName("两个被豁免字段缺省时取契约声明的默认值")
    void theTwoExemptFieldsHaveDeclaredDefaults() {
        String json = """
                {
                  "organization": {"name": "边检科技", "shortName": "bjkj",
                                   "domain": "io.github.itaudio", "product": "agent"},
                  "coordinates": {"groupId": "io.github.itaudio", "artifactIdPrefix": "agent-platform",
                                  "version": "1.0.0-SNAPSHOT", "packageRoot": "io.github.itaudio"},
                  "nexus": {"enabled": true, "url": "https://nexus.internal/",
                            "snapshotUrl": "https://nexus.internal/snap/", "serverId": "nexus-internal"},
                  "platform": {"baseUrl": "https://agent-platform.internal",
                               "defaultModel": "qwen3-max", "tokenEnv": "AGENT_PLATFORM_TOKEN"},
                  "observability": {"otlpEndpoint": "http://otel:4317", "serviceName": "agent-platform"}
                }
                """;

        ScaffoldConfig config = ScaffoldConfigLoader.parse(json);

        assertThat(config.observability().effectiveSampleRatio()).isEqualTo(1.0d);
        assertThat(config.platform().effectiveTenant()).isEqualTo("default");
    }

    @Test
    @DisplayName("投影层给出的派生值与配置本体逐字一致")
    void projectionDerivesValuesConsistently() throws IOException {
        ScaffoldConfig config = ScaffoldConfigLoader.parse(sampleJson());
        ScaffoldConfigProjection projection = new ScaffoldConfigProjection(config);

        assertThat(projection.groupId()).isEqualTo(config.coordinates().groupId());
        assertThat(projection.artifactIdPrefix()).isEqualTo(config.coordinates().artifactIdPrefix());
        assertThat(projection.version()).isEqualTo(config.coordinates().version());
        assertThat(projection.packageRoot()).isEqualTo(config.coordinates().packageRoot());
        assertThat(projection.nexusUrl()).isEqualTo(config.nexus().url());
        assertThat(projection.nexusSnapshotUrl()).isEqualTo(config.nexus().snapshotUrl());
        assertThat(projection.nexusServerId()).isEqualTo(config.nexus().serverId());
        assertThat(projection.nexusEnabled()).isEqualTo(config.nexus().nexusEnabled());
        assertThat(projection.platformBaseUrl()).isEqualTo(config.platform().baseUrl());
        assertThat(projection.defaultModel()).isEqualTo(config.platform().defaultModel());
        assertThat(projection.defaultTenant()).isEqualTo(config.platform().effectiveTenant());
        assertThat(projection.platformTokenEnv()).isEqualTo(config.platform().tokenEnv());
        assertThat(projection.otlpEndpoint()).isEqualTo(config.observability().otlpEndpoint());
        assertThat(projection.otelServiceName()).isEqualTo(config.observability().serviceName());
        assertThat(projection.otelSampleRatio()).isEqualTo(config.observability().effectiveSampleRatio());
        assertThat(projection.defaultCapabilities()).isEqualTo(config.capabilities());

        assertThat(projection.archetypeCoordinates().groupId()).isEqualTo("io.github.itaudio");
        assertThat(projection.archetypeCoordinates().artifactId())
                .isEqualTo("agent-platform-archetype");
        assertThat(projection.archetypeCoordinates().version()).isEqualTo("1.0.0-SNAPSHOT");
    }

    @Test
    @DisplayName("同一份配置投影两次得到完全相同的派生值（确定性）")
    void projectionIsDeterministic() throws IOException {
        String json = sampleJson();

        ScaffoldConfigProjection first =
                new ScaffoldConfigProjection(ScaffoldConfigLoader.parse(json));
        ScaffoldConfigProjection second =
                new ScaffoldConfigProjection(ScaffoldConfigLoader.parse(json));

        assertThat(first.groupId()).isEqualTo(second.groupId());
        assertThat(first.artifactIdPrefix()).isEqualTo(second.artifactIdPrefix());
        assertThat(first.version()).isEqualTo(second.version());
        assertThat(first.nexusUrl()).isEqualTo(second.nexusUrl());
        assertThat(first.nexusServerId()).isEqualTo(second.nexusServerId());
        assertThat(first.platformBaseUrl()).isEqualTo(second.platformBaseUrl());
        assertThat(first.defaultCapabilities()).isEqualTo(second.defaultCapabilities());
    }

    @Test
    @DisplayName("顶层字段名与配置向导页面产出的结构逐字对齐")
    void topLevelFieldNamesMatchTheWizardStructure() throws IOException {
        List<String> names = ScaffoldConfigLoader.topLevelFieldNames(sampleJson());

        assertThat(names).containsExactlyInAnyOrder(
                "organization", "coordinates", "nexus", "platform", "observability", "capabilities");
    }
}
