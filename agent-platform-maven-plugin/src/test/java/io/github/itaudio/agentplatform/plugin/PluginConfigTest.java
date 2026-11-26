package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.config.ScaffoldConfigException;
import io.github.itaudio.agentplatform.config.SecretScanner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 插件侧配置定位与读取的测试。
 */
class PluginConfigTest {

    /**
     * 写出一份配置文件。
     *
     * @param directory 目录
     * @param name 文件名
     * @param json 内容
     * @return 文件路径
     * @throws IOException 写文件失败时抛出
     */
    private static Path writeConfig(Path directory, String name, String json) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve(name);
        Files.writeString(file, json, StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 一份最小可用的配置 JSON。
     *
     * @return JSON 文本
     */
    private static String minimalConfig() {
        return """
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
    }

    @Test
    @DisplayName("从指定文件读取配置并给出各字段")
    void configIsReadFromAnExplicitFile(@TempDir Path temp) throws IOException {
        Path file = writeConfig(temp, "agent-platform-config.json", minimalConfig());

        PluginConfig config = PluginConfig.fromFile(file);

        assertThat(config.projection().groupId()).isEqualTo("io.github.itaudio");
        assertThat(config.projection().artifactIdPrefix()).isEqualTo("agent-platform");
        assertThat(config.projection().version()).isEqualTo("1.0.0-SNAPSHOT");
        assertThat(config.projection().nexusUrl()).isEqualTo("https://nexus.internal/");
        assertThat(config.projection().nexusServerId()).isEqualTo("nexus-internal");
        assertThat(config.projection().platformBaseUrl()).isEqualTo("https://agent-platform.internal");
        assertThat(config.projection().defaultModel()).isEqualTo("qwen3-max");
        assertThat(config.source()).isEqualTo(file.toAbsolutePath());
    }

    @Test
    @DisplayName("从工程目录向上逐级查找配置文件")
    void configIsFoundByWalkingUpwardsFromTheProjectDirectory(@TempDir Path temp)
            throws IOException {
        writeConfig(temp, "agent-platform-config.json", minimalConfig());
        Path nested = temp.resolve("sub").resolve("deeper");
        Files.createDirectories(nested);

        PluginConfig config = PluginConfig.fromProject(nested);

        assertThat(config.projection().groupId()).isEqualTo("io.github.itaudio");
        assertThat(config.source().getFileName().toString())
                .isEqualTo("agent-platform-config.json");
    }

    @Test
    @DisplayName("就近的配置优先于上层的配置")
    void theNearestConfigWins(@TempDir Path temp) throws IOException {
        writeConfig(temp, "agent-platform-config.json", minimalConfig());
        Path nested = temp.resolve("sub");
        String nestedConfig = minimalConfig().replace("io.github.itaudio", "com.nested.nearest");
        writeConfig(nested, "agent-platform-config.json", nestedConfig);

        PluginConfig config = PluginConfig.fromProject(nested);

        assertThat(config.projection().groupId())
                .as("就近的配置必须优先")
                .isEqualTo("com.nested.nearest");
    }

    @Test
    @DisplayName("找不到配置时报出可诊断的错误并列出已查找位置")
    void missingConfigIsRejectedWithSearchedLocations(@TempDir Path temp) {
        assertThatThrownBy(() -> PluginConfig.fromProject(temp))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("agent-platform-config.json")
                .hasMessageContaining("已查找");
    }

    @Test
    @DisplayName("配置格式非法时报出可定位的错误")
    void malformedConfigIsRejected(@TempDir Path temp) throws IOException {
        Path file = writeConfig(temp, "agent-platform-config.json", "{ not json ");

        assertThatThrownBy(() -> PluginConfig.fromFile(file))
                .isInstanceOf(ScaffoldConfigException.class)
                .hasMessageContaining("配置格式非法");
    }

    @Test
    @DisplayName("插件配置不含任何凭据字段（凭据只来自 settings.xml 与环境变量）")
    void thePluginConfigCarriesNoCredential(@TempDir Path temp) throws IOException {
        Path file = writeConfig(temp, "agent-platform-config.json", minimalConfig());

        PluginConfig config = PluginConfig.fromFile(file);

        assertThat(SecretScanner.scan(AgentManifestJson.write(
                new AgentManifest(
                        "v1",
                        new AgentManifest.Coordinates("g", "a", "1.0.0", "jar"),
                        "n", "1.0.0", java.util.List.of(), "2.0.4",
                        java.util.List.of(), java.util.List.of(), ""))))
                .isEmpty();

        for (var method : PluginConfig.class.getDeclaredMethods()) {
            if (method.getParameterCount() != 0) {
                continue;
            }
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            assertThat(name)
                    .as("插件配置不得暴露凭据型访问器: %s", method.getName())
                    .doesNotContain("password")
                    .doesNotContain("secret")
                    .doesNotContain("credential");
        }
    }
}
