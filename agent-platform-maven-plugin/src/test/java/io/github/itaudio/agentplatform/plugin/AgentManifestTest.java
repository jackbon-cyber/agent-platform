package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.config.SecretScanner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 描述清单的测试 —— 坐标、能力集合、框架版本、依赖、集成声明与内容校验值。
 */
class AgentManifestTest {

    /**
     * 构造一份描述清单。
     *
     * @return 描述清单
     */
    private static AgentManifest sampleManifest() {
        return new AgentManifest(
                "v1",
                new AgentManifest.Coordinates(
                        "io.github.itaudio", "demo-agent", "1.0.0-SNAPSHOT", "jar"),
                "demo-agent",
                "1.0.0",
                List.of("memory.shortterm", "permission"),
                "2.0.4",
                List.of(new AgentManifest.DependencyRef(
                        "io.github.itaudio", "shared-tools", "0.2.0", "compile")),
                List.of("crm-primary"),
                "abc123");
    }

    @Test
    @DisplayName("描述清单记录坐标、能力集合、框架版本、依赖与集成声明")
    void theManifestRecordsEveryRequiredField() {
        AgentManifest manifest = sampleManifest();

        assertThat(manifest.coordinates().groupId()).isEqualTo("io.github.itaudio");
        assertThat(manifest.coordinates().artifactId()).isEqualTo("demo-agent");
        assertThat(manifest.coordinates().version()).isEqualTo("1.0.0-SNAPSHOT");
        assertThat(manifest.coordinates().packaging()).isEqualTo("jar");

        assertThat(manifest.agentName()).isEqualTo("demo-agent");
        assertThat(manifest.agentVersion()).isEqualTo("1.0.0");

        assertThat(manifest.capabilities()).containsExactly("memory.shortterm", "permission");
        assertThat(manifest.agentscopeVersion()).isEqualTo("2.0.4");

        assertThat(manifest.dependencies()).hasSize(1);
        assertThat(manifest.dependencies().get(0).artifactId()).isEqualTo("shared-tools");

        assertThat(manifest.integrations()).containsExactly("crm-primary");

        assertThat(manifest.checksum()).isEqualTo("abc123");
    }

    @Test
    @DisplayName("序列化往返一致")
    void serializationRoundTrips() throws IOException {
        AgentManifest manifest = sampleManifest();

        String json = AgentManifestJson.write(manifest);
        AgentManifest restored = AgentManifestJson.read(json);

        assertThat(restored).isEqualTo(manifest);
    }

    @Test
    @DisplayName("同一份清单两次序列化得到逐字相同的文本（序列化顺序稳定）")
    void serializationIsStable() {
        AgentManifest manifest = sampleManifest();

        assertThat(AgentManifestJson.write(manifest))
                .as("序列化顺序必须稳定，否则内容校验值会随序列化时机漂移")
                .isEqualTo(AgentManifestJson.write(manifest));
    }

    @Test
    @DisplayName("能力集合顺序稳定 —— 与定义文件中的声明顺序一致")
    void capabilityOrderIsStable() {
        AgentManifest manifest = sampleManifest();

        assertThat(manifest.capabilityList())
                .containsExactly("memory.shortterm", "permission");
    }

    @Test
    @DisplayName("依赖可按坐标索引")
    void dependenciesAreIndexableByCoordinate() {
        AgentManifest manifest = sampleManifest();

        assertThat(manifest.dependenciesByCoordinate())
                .containsKey("io.github.itaudio:shared-tools");
        assertThat(manifest.dependenciesByCoordinate().get("io.github.itaudio:shared-tools").version())
                .isEqualTo("0.2.0");
    }

    @Test
    @DisplayName("序列化结果不含任何凭据字段或凭据明文")
    void serializedManifestCarriesNoCredentialField() {
        String json = AgentManifestJson.write(sampleManifest());

        assertThat(SecretScanner.scan(json))
                .as("描述清单里不得出现任何凭据明文")
                .isEmpty();
        for (String forbidden : List.of("password", "secret", "credential", "apiKey", "accessKey")) {
            assertThat(json.toLowerCase(java.util.Locale.ROOT))
                    .as("描述清单不得出现凭据型字段名: %s", forbidden)
                    .doesNotContain("\"" + forbidden.toLowerCase(java.util.Locale.ROOT) + "\"");
        }
    }

    @Test
    @DisplayName("描述清单可被读回且不含凭据字段")
    void theManifestHasNoCredentialTypedAccessor() {
        for (var method : AgentManifest.class.getDeclaredMethods()) {
            if (method.getParameterCount() != 0) {
                continue;
            }
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            assertThat(name)
                    .as("描述清单不得暴露凭据型访问器: %s", method.getName())
                    .doesNotContain("password")
                    .doesNotContain("secret")
                    .doesNotContain("credential");
        }
    }

    @Test
    @DisplayName("清单的空列表缺省为非空列表（序列化后字段不会丢）")
    void emptyListsAreNormalized() {
        AgentManifest manifest = new AgentManifest(
                "v1",
                new AgentManifest.Coordinates("g", "a", "1.0.0", "jar"),
                "n",
                "1.0.0",
                null,
                "2.0.4",
                null,
                null,
                "");

        assertThat(manifest.capabilities()).isEmpty();
        assertThat(manifest.dependencies()).isEmpty();
        assertThat(manifest.integrations()).isEmpty();

        String json = AgentManifestJson.write(manifest);
        assertThat(json).contains("\"capabilities\"").contains("\"dependencies\"");
    }

    @Test
    @DisplayName("坐标字符串为 groupId:artifactId:version")
    void coordinateStringUsesTheConventionalForm() {
        assertThat(sampleManifest().coordinateString())
                .isEqualTo("io.github.itaudio:demo-agent:1.0.0-SNAPSHOT");
    }

    @Test
    @DisplayName("清单可被工具类读回并保留中文等非 ASCII 内容")
    void theManifestRoundTripsNonAsciiContent() throws IOException {
        AgentManifest manifest = new AgentManifest(
                "v1",
                new AgentManifest.Coordinates("io.github.itaudio", "演示智能体", "1.0.0", "jar"),
                "演示智能体",
                "1.0.0",
                List.of("memory.shortterm"),
                "2.0.4",
                List.of(),
                List.of("crm-primary"),
                "abc123");

        String json = AgentManifestJson.write(manifest);
        assertThat(json).contains("演示智能体");
        assertThat(AgentManifestJson.read(json)).isEqualTo(manifest);
    }

    @Test
    @DisplayName("清单序列化使用 UTF-8，中文不被转义成乱码")
    void theManifestIsWrittenInUtf8() throws IOException {
        AgentManifest manifest = new AgentManifest(
                "v1",
                new AgentManifest.Coordinates("io.github.itaudio", "a", "1.0.0", "jar"),
                "智能体",
                "1.0.0",
                List.of(),
                "2.0.4",
                List.of(),
                List.of(),
                "");

        Path temp = Files.createTempFile("manifest", ".json");
        try {
            Files.writeString(temp, AgentManifestJson.write(manifest), StandardCharsets.UTF_8);
            String readBack = Files.readString(temp, StandardCharsets.UTF_8);
            assertThat(readBack).contains("智能体");
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
