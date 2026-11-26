package io.github.itaudio.agentplatform.plugin.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 发布凭据读取路径的测试（tasks.md 8.9）。
 *
 * <p><b>测的是凭据解析本身</b>：不经过 Mojo、不经过 Maven 运行时 ——
 * 断言的是「凭据从哪来、优先级如何、缺失时是否报错」。
 */
class DeployCredentialResolverTest {

    /** 环境变量读取器 —— 注入确定的值。 */
    private static final class FixedEnvironment
            implements DeployCredentialResolver.EnvironmentReader {

        /** 变量表。 */
        private final Map<String, String> values = new HashMap<>();

        /**
         * 设置一个变量。
         *
         * @param name  变量名
         * @param value 变量值
         */
        void put(String name, String value) {
            values.put(name, value);
        }

        @Override
        public String read(String name) {
            return values.get(name);
        }
    }

    /**
     * 构造一份带 server 条目的 settings.xml。
     *
     * @param directory 目录
     * @param serverId  server 标识
     * @param username  用户名
     * @param password  密码
     * @return 文件路径
     * @throws IOException 写文件失败时抛出
     */
    private static Path writeSettings(
            Path directory,
            String serverId,
            String username,
            String password) throws IOException {
        Path file = directory.resolve("settings.xml");
        Files.writeString(file, """
                <?xml version="1.0" encoding="UTF-8"?>
                <settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
                  <servers>
                    <server>
                      <id>%s</id>
                      <username>%s</username>
                      <password>%s</password>
                    </server>
                  </servers>
                </settings>
                """.formatted(serverId, username, password), StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 构造一个空的 server 配置来源。
     *
     * @return 来源
     */
    private static DeployCredentialResolver.MavenSettingsServerSource emptySettings() {
        return new DeployCredentialResolver.MavenSettingsServerSource() {
            @Override
            public java.util.Optional<MavenServerEntry> find(String serverId) {
                return java.util.Optional.empty();
            }

            @Override
            public String location() {
                return "（无 server 配置）";
            }
        };
    }

    @Test
    @DisplayName("8.9 优先从环境变量读取发布凭据")
    void environmentVariableTakesPrecedence(@TempDir Path temp) throws IOException {
        Path settings = writeSettings(temp, "nexus-internal", "settings-user", "settings-pass");
        FixedEnvironment environment = new FixedEnvironment();
        environment.put("NEXUS_INTERNAL_USERNAME", "env-user");
        environment.put("NEXUS_INTERNAL_PASSWORD", "env-pass");

        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), environment);

        RepositoryCredentials credentials =
                resolver.resolveRepositoryCredentials("nexus-internal");

        assertThat(credentials.source())
                .as("环境变量优先于 server 配置")
                .isEqualTo(RepositoryCredentials.SOURCE_ENVIRONMENT);
        assertThat(credentials.secret()).isEqualTo("env-pass");
        assertThat(credentials.username()).isEqualTo("env-user");
    }

    @Test
    @DisplayName("8.9 环境变量缺失时回落到本地构建配置的 server 条目")
    void fallsBackToTheMavenSettingsServerEntry(@TempDir Path temp) throws IOException {
        Path settings = writeSettings(temp, "nexus-internal", "settings-user", "settings-pass");
        FixedEnvironment environment = new FixedEnvironment();

        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), environment);

        RepositoryCredentials credentials =
                resolver.resolveRepositoryCredentials("nexus-internal");

        assertThat(credentials.source())
                .isEqualTo(RepositoryCredentials.SOURCE_MAVEN_SETTINGS);
        assertThat(credentials.secret()).isEqualTo("settings-pass");
        assertThat(credentials.username()).isEqualTo("settings-user");
    }

    @Test
    @DisplayName("8.9 两个来源都拿不到凭据时明确报错，不静默用空凭据")
    void missingCredentialsAreRejectedWithDiagnostics(@TempDir Path temp) {
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                emptySettings(), new FixedEnvironment());

        assertThatThrownBy(() -> resolver.resolveRepositoryCredentials("nexus-internal"))
                .isInstanceOf(DeployCredentialException.class)
                .hasMessageContaining("nexus-internal")
                .hasMessageContaining("NEXUS_INTERNAL_PASSWORD")
                .hasMessageContaining("不会以空凭据继续发布");
    }

    @Test
    @DisplayName("8.9 未配置 serverId 时明确报错")
    void missingServerIdIsRejected(@TempDir Path temp) {
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                emptySettings(), new FixedEnvironment());

        assertThatThrownBy(() -> resolver.resolveRepositoryCredentials("  "))
                .isInstanceOf(DeployCredentialException.class)
                .hasMessageContaining("serverId");
    }

    @Test
    @DisplayName("8.9 平台令牌只从环境变量读取，缺失时明确报错")
    void platformTokenComesFromTheEnvironmentOnly(@TempDir Path temp) throws IOException {
        Path settings = writeSettings(temp, "nexus-internal", "u", "p");
        FixedEnvironment environment = new FixedEnvironment();
        environment.put("AGENT_PLATFORM_TOKEN", "platform-token-value");

        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), environment);

        RepositoryCredentials credentials = resolver.resolvePlatformCredentials("AGENT_PLATFORM_TOKEN");

        assertThat(credentials.secret()).isEqualTo("platform-token-value");
        assertThat(credentials.source()).isEqualTo(RepositoryCredentials.SOURCE_ENVIRONMENT);
    }

    @Test
    @DisplayName("8.9 平台令牌环境变量缺失时明确报错，不静默用空凭据")
    void missingPlatformTokenIsRejected(@TempDir Path temp) {
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                emptySettings(), new FixedEnvironment());

        assertThatThrownBy(() -> resolver.resolvePlatformCredentials("AGENT_PLATFORM_TOKEN"))
                .isInstanceOf(DeployCredentialException.class)
                .hasMessageContaining("AGENT_PLATFORM_TOKEN")
                .hasMessageContaining("不会以空凭据继续登记");
    }

    @Test
    @DisplayName("8.9 平台令牌环境变量未配置时明确报错")
    void missingPlatformTokenVariableNameIsRejected(@TempDir Path temp) {
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                emptySettings(), new FixedEnvironment());

        assertThatThrownBy(() -> resolver.resolvePlatformCredentials(null))
                .isInstanceOf(DeployCredentialException.class)
                .hasMessageContaining("tokenEnv");
    }

    @Test
    @DisplayName("8.9 serverId 规范化后得到确定的环境变量名")
    void theServerIdIsNormalizedIntoDeterministicVariableNames() {
        assertThat(DeployCredentialResolver.normalizeServerId("nexus-internal"))
                .isEqualTo("NEXUS_INTERNAL");
        assertThat(DeployCredentialResolver.normalizeServerId("nexus.internal"))
                .isEqualTo("NEXUS_INTERNAL");
    }

    @Test
    @DisplayName("8.9 凭据的日志描述不包含密钥")
    void theCredentialDescriptionNeverLeaksTheSecret(@TempDir Path temp) throws IOException {
        Path settings = writeSettings(temp, "nexus-internal", "u", "super-secret-value");
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), new FixedEnvironment());

        RepositoryCredentials credentials = resolver.resolveRepositoryCredentials("nexus-internal");

        assertThat(credentials.toString())
                .as("凭据对象的字符串形式不得包含密钥")
                .doesNotContain("super-secret-value");
        assertThat(credentials.describe())
                .as("凭据的日志描述不得包含密钥")
                .doesNotContain("super-secret-value");
    }

    @Test
    @DisplayName("8.9 settings.xml 里没有对应 server 条目时读不到凭据")
    void anAbsentServerEntryYieldsNoCredential(@TempDir Path temp) throws IOException {
        Path settings = writeSettings(temp, "other-server", "u", "p");
        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), new FixedEnvironment());

        assertThatThrownBy(() -> resolver.resolveRepositoryCredentials("nexus-internal"))
                .isInstanceOf(DeployCredentialException.class);
    }
}
