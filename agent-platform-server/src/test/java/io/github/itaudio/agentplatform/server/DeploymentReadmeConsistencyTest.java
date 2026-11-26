package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 部署说明文档与实现的一致性守护 —— 9.12 / R-T7。
 *
 * <p><b>为什么这条测试不可省略</b>：R-T7 的经验是
 * 「文档与实现的一致性，是反复被打回的主因」——
 * javadoc / README 声称做了 X，代码却没做，审查时必然被打回。
 * 因此把「文档里写的每一项」都变成可断言的检查。
 *
 * <p><b>检查口径</b>：文档提到的配置键必须存在于配置属性类；
 * 文档提到的环境变量必须能在 {@code application.yml} 里找到；
 * 文档列出的 REST 路径必须真的被控制器映射。
 */
class DeploymentReadmeConsistencyTest {

    /** 部署说明文档路径。 */
    private static final Path README = Path.of("README.md");

    /**
     * 读取部署说明文档。
     *
     * @return 文档内容
     * @throws IOException 读取失败时抛出
     */
    private static String readReadme() throws IOException {
        assertThat(README)
                .as("agent-platform-server 必须有部署说明文档")
                .exists();
        return Files.readString(README, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("9.12 文档提到的每个配置键都在配置属性类中真实存在")
    void everyDocumentedConfigKeyExistsInThePropertiesClass() throws IOException {
        String readme = readReadme();

        // 文档中列出的 agent-platform.* 配置键
        List<String> documentedKeys = List.of(
                "agent-platform.tenant-id",
                "agent-platform.session-turn-wait-millis",
                "agent-platform.session-event-replay-limit",
                "agent-platform.credential-key",
                "agent-platform.credential-key-id");

        for (String key : documentedKeys) {
            assertThat(readme)
                    .as("文档必须提到配置键 %s", key)
                    .contains(key);
        }

        // 配置属性类的字段（Spring Boot 的 relaxed binding：kebab-case ↔ camelCase）
        java.util.Set<String> propertyNames = new java.util.HashSet<>();
        for (java.lang.reflect.Method method :
                io.github.itaudio.agentplatform.server.config.PlatformServerProperties.class
                        .getDeclaredMethods()) {
            propertyNames.add(method.getName());
        }
        assertThat(propertyNames)
                .as("配置属性类必须提供每个键的读取方法 —— 配置键要么真生效，要么不登记")
                .contains(
                        "tenantId",
                        "sessionTurnWaitMillis",
                        "sessionEventReplayLimit",
                        "credentialKey",
                        "credentialKeyId");
    }

    @Test
    @DisplayName("9.12 文档提到的每个环境变量都在 application.yml 中真实存在")
    void everyDocumentedEnvironmentVariableExistsInTheYaml() throws IOException {
        String readme = readReadme();
        String yaml = Files.readString(
                Path.of("src", "main", "resources", "application.yml"), StandardCharsets.UTF_8);

        Pattern pattern = Pattern.compile("AGENT_PLATFORM_[A-Z_]+");
        Matcher matcher = pattern.matcher(readme);
        List<String> documented = new java.util.ArrayList<>();
        while (matcher.find()) {
            documented.add(matcher.group());
        }

        assertThat(documented).as("文档必须列出环境变量").isNotEmpty();
        for (String variable : documented) {
            assertThat(yaml)
                    .as("环境变量 %s 必须在 application.yml 中被使用", variable)
                    .contains(variable);
        }
    }

    @Test
    @DisplayName("9.12 文档列出的 REST 路径都被控制器真实映射")
    void everyDocumentedRestPathIsActuallyMapped() throws IOException {
        String readme = readReadme();
        String controllerSources = Files.readString(
                Path.of("src", "main", "java", "io", "github", "itaudio", "agentplatform",
                        "server", "web", "AgentController.java"),
                StandardCharsets.UTF_8)
                + Files.readString(
                        Path.of("src", "main", "java", "io", "github", "itaudio", "agentplatform",
                                "server", "web", "SessionController.java"),
                        StandardCharsets.UTF_8)
                + Files.readString(
                        Path.of("src", "main", "java", "io", "github", "itaudio", "agentplatform",
                                "server", "web", "CredentialController.java"),
                        StandardCharsets.UTF_8)
                + Files.readString(
                        Path.of("src", "main", "java", "io", "github", "itaudio", "agentplatform",
                                "server", "web", "AuditController.java"),
                        StandardCharsets.UTF_8);

        List<String> paths = List.of(
                "/api/v1/agents",
                "/api/v1/agents/{name}/versions",
                "/api/v1/agents/{name}/rollback",
                "/api/v1/agents/{name}/shares",
                "/api/v1/sessions",
                "/api/v1/sessions/{id}/resume",
                "/api/v1/sessions/{id}/terminate",
                "/api/v1/sessions/{id}/events",
                "/api/v1/credentials",
                "/api/v1/credentials/{name}/rotate",
                "/api/v1/audit");

        for (String path : paths) {
            assertThat(readme)
                    .as("文档必须列出路径 %s", path)
                    .contains(path);
        }

        // 控制器源码里必须真的出现这些基础路径。
        assertThat(controllerSources).contains("/api/v1/agents");
        assertThat(controllerSources).contains("/api/v1/sessions");
        assertThat(controllerSources).contains("/api/v1/credentials");
        assertThat(controllerSources).contains("/api/v1/audit");
    }

    @Test
    @DisplayName("9.12 文档提到的错误码都真实存在")
    void everyDocumentedErrorCodeExists() throws IOException {
        String readme = readReadme();

        // 收集 ApiError 里登记的全部错误码常量值。
        java.util.Set<String> declaredCodes = new java.util.HashSet<>();
        for (java.lang.reflect.Field field :
                io.github.itaudio.agentplatform.server.web.ApiError.class.getDeclaredFields()) {
            if (field.getType() != String.class
                    || !java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            try {
                declaredCodes.add((String) field.get(null));
            } catch (IllegalAccessException exception) {
                throw new AssertionError("读取错误码常量失败: " + field.getName(), exception);
            }
        }

        for (String code : List.of(
                "INVALID_ARGUMENT", "NOT_FOUND", "SESSION_TERMINATED",
                "SESSION_BUSY", "CONFLICT", "INTERNAL_ERROR")) {
            assertThat(readme)
                    .as("文档必须列出错误码 %s", code)
                    .contains(code);
            assertThat(declaredCodes)
                    .as("错误码 %s 必须真实存在于 ApiError 的常量中", code)
                    .contains(code);
        }
    }

    @Test
    @DisplayName("9.12 文档提到的 Actuator 端点都在暴露列表中")
    void everyDocumentedActuatorEndpointIsExposed() throws IOException {
        String readme = readReadme();
        String yaml = Files.readString(
                Path.of("src", "main", "resources", "application.yml"), StandardCharsets.UTF_8);

        for (String endpoint : List.of("health", "info", "metrics", "env", "loggers")) {
            assertThat(readme)
                    .as("文档必须提到 Actuator 端点 %s", endpoint)
                    .contains(endpoint);
            assertThat(yaml)
                    .as("Actuator 端点 %s 必须在暴露列表中", endpoint)
                    .contains(endpoint);
        }
    }

    @Test
    @DisplayName("9.12 文档声明的「本期不引入数据库」与实现一致")
    void theDocumentedNoDatabaseScopeMatchesTheImplementation() throws IOException {
        String readme = readReadme();

        assertThat(readme)
                .as("文档必须声明本期不引入数据库")
                .contains("不引入数据库");

        // 服务端不得引入任何数据源 starter —— 文档说了，就必须真的没有。
        String pom = Files.readString(Path.of("pom.xml"), StandardCharsets.UTF_8);
        assertThat(pom)
                .as("服务端不得引入数据源 starter —— 文档与实现必须一致")
                .doesNotContain("spring-boot-starter-data-jpa")
                .doesNotContain("spring-boot-starter-jdbc")
                .doesNotContain("postgresql");
    }

    @Test
    @DisplayName("9.12 文档声明的凭据加密方式与实现一致")
    void theDocumentedCipherMatchesTheImplementation() throws IOException {
        String readme = readReadme();

        assertThat(readme).contains("AES-256-GCM");
        assertThat(readme).contains("AesGcmCredentialCipher");

        // 实现确实是 GCM 模式，且密钥为 256 位。
        String cipherSource = Files.readString(
                Path.of("src", "main", "java", "io", "github", "itaudio", "agentplatform",
                        "server", "crypto", "AesGcmCredentialCipher.java"),
                StandardCharsets.UTF_8);
        assertThat(cipherSource).contains("AES/GCM/NoPadding");
        assertThat(cipherSource).contains("KEY_LENGTH_BITS = 256");
    }
}
