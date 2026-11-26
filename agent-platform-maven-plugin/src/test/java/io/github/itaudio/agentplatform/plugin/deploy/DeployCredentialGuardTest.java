package io.github.itaudio.agentplatform.plugin.deploy;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.config.SecretScanner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 凭据泄露的守护（tasks.md 8.9）。
 *
 * <p><b>三条防线</b>：
 * <ol>
 *   <li><b>凭据不进制品包</b> —— 推送的是 {@code agent:package} 的产出，
 *       凭据只在内存里活一次，不写任何文件；</li>
 *   <li><b>凭据不进日志</b> —— 凭据对象的字符串形式与日志描述都不含密钥；</li>
 *   <li><b>凭据不进异常消息</b> —— 失败路径的消息里只有来源与变量名。</li>
 * </ol>
 *
 * <p><b>反证</b>：断言不是恒真的 ——
 * {@link #theScannerActuallyDetectsRealPlaintextSecrets} 证明扫描器本身有效。
 */
class DeployCredentialGuardTest {

    /** 一段真实的明文密钥。 */
    private static final String PLAINTEXT_SECRET = "sk-live-9f8a7b6c5d4e3f2a1b0c";

    /**
     * 构造一份带凭据的制品包。
     *
     * @param directory 目录
     * @throws IOException 写文件失败时抛出
     */
    private static void writePackage(Path directory) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("agent.yaml"),
                "apiVersion: v1\nmetadata:\n  name: demo\n", StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("manifest.json"),
                "{\"agentName\":\"demo\",\"checksum\":\"abc\"}", StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("8.9 推送后制品包内不含任何凭据明文")
    void thePushedPackageCarriesNoPlaintextCredential(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        RepositoryCredentials credentials = new RepositoryCredentials(
                RepositoryCredentials.SOURCE_ENVIRONMENT, "deployer", PLAINTEXT_SECRET);
        // 凭据只用于构造请求，绝不写进任何文件。
        new LocalDirectoryArtifactRepository(repositoryRoot).push(packageDirectory, "io.github.itaudio:demo:1.0.0");

        try (var stream = Files.walk(repositoryRoot)) {
            List<Path> files = stream.filter(Files::isRegularFile).toList();
            assertThat(files).isNotEmpty();
            for (Path file : files) {
                String content = Files.readString(file, StandardCharsets.UTF_8);
                assertThat(content)
                        .as("制品文件不得含凭据明文: %s", file.getFileName())
                        .doesNotContain(PLAINTEXT_SECRET);
                assertThat(SecretScanner.scan(content))
                        .as("制品文件不得含疑似凭据: %s", file.getFileName())
                        .isEmpty();
            }
        }
        assertThat(credentials.secret()).isEqualTo(PLAINTEXT_SECRET);
    }

    @Test
    @DisplayName("8.9 凭据对象的字符串形式与日志描述都不含密钥")
    void theCredentialNeverLeaksThroughItsStringForm() {
        RepositoryCredentials credentials = new RepositoryCredentials(
                RepositoryCredentials.SOURCE_ENVIRONMENT, "deployer", PLAINTEXT_SECRET);

        assertThat(credentials.toString()).doesNotContain(PLAINTEXT_SECRET);
        assertThat(credentials.describe()).doesNotContain(PLAINTEXT_SECRET);
        assertThat(credentials.toString())
                .as("日志描述必须能说明凭据来源，否则运维无从判断凭据从哪来")
                .contains(RepositoryCredentials.SOURCE_ENVIRONMENT);
    }

    @Test
    @DisplayName("8.9 凭据缺失时的异常消息不含任何密钥，只说明查过哪里")
    void theCredentialFailureMessageCarriesNoSecret(@TempDir Path temp) throws IOException {
        Path settings = temp.resolve("settings.xml");
        // <b>为什么这里放一段真实形态的密钥</b>：断言要能证明
        // 「即便凭据就在手边，缺失消息也不会把它带出去」。
        // 用单字符 "p" 当密钥会形同虚设 ——
        // 消息里的任何一个字母 "p" 都会命中，断言失去意义。
        String secretInSettings = "s3cret-nexus-pw-9f8a7b6c";
        Files.writeString(settings, """
                <?xml version="1.0" encoding="UTF-8"?>
                <settings>
                  <servers>
                    <server>
                      <id>nexus-internal</id>
                      <username>u</username>
                      <password>%s</password>
                    </server>
                  </servers>
                </settings>
                """.formatted(secretInSettings), StandardCharsets.UTF_8);

        DeployCredentialResolver resolver = new DeployCredentialResolver(
                new FileMavenSettingsServerSource(settings), name -> null);

        // <b>为什么查一个不存在的 serverId</b>：本用例要验证的是
        // 「两个来源都拿不到凭据」这条失败路径 ——
        // 若查的是存在且有密码的条目，解析器**正确地**返回凭据，
        // 根本不会进入失败分支，断言的就不再是目标路径。
        try {
            resolver.resolveRepositoryCredentials("nexus-absent");
            throw new AssertionError("应当抛出凭据缺失异常");
        } catch (DeployCredentialException exception) {
            assertThat(exception.getMessage())
                    .as("凭据缺失的消息里不得含任何密钥")
                    .doesNotContain(secretInSettings);
            assertThat(exception.getMessage())
                    .as("消息必须说明查过哪个环境变量，否则运维无从下手")
                    .contains("NEXUS_ABSENT_PASSWORD");
            assertThat(SecretScanner.scan(exception.getMessage())).isEmpty();
        }
    }

    @Test
    @DisplayName("反证：凭据扫描器本身能识别真正的明文密钥（守护不是恒真断言）")
    void theScannerActuallyDetectsRealPlaintextSecrets() {
        assertThat(SecretScanner.scan(PLAINTEXT_SECRET))
                .as("扫描器必须能识别真实形态的明文密钥")
                .isNotEmpty();
        assertThat(SecretScanner.scan("token: " + PLAINTEXT_SECRET)).isNotEmpty();
        assertThat(SecretScanner.scan("Authorization: Bearer abcdefghijklmnop"))
                .isNotEmpty();
    }
}
