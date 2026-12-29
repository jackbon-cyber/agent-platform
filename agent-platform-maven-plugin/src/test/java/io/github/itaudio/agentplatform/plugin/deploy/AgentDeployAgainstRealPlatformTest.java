package io.github.itaudio.agentplatform.plugin.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * {@code agent:deploy} 与<b>真实运行中的平台</b>的集成验证 —— tasks.md 8.8。
 *
 * <p><b>真的起一个平台进程</b>（Spring Boot，RANDOM_PORT），
 * 用真实的 HTTP 通道完成注册 —— 断言的是<b>真的平台行为</b>，不是替身。
 * 这条要求来自任务书：「deploy 必须真调平台，不能用 mock 冒充」。
 *
 * <p><b>测的是 deploy 本身</b>：每条断言都从平台的<b>对外出口</b>
 * （REST 查询当前生效版本）读状态，而不是调被测对象的内部方法。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = io.github.itaudio.agentplatform.server.PlatformServerApplication.class,
        properties = "agent-platform.security.hmac-key=plugin-deploy-test-key")
class AgentDeployAgainstRealPlatformTest {

    /** 平台端口。 */
    @LocalServerPort
    private int port;

    /** 智能体名称。 */
    private static final String AGENT_NAME = "deployed-by-maven";

    /** 智能体版本。 */
    private static final String VERSION = "2.3.4";

    /** 制品坐标。 */
    private static final String COORDINATES = "io.github.itaudio:deployed-by-maven:2.3.4";

    /** 定义原文。 */
    private static final String SPEC_YAML = """
            apiVersion: v1
            metadata:
              name: deployed-by-maven
              version: 2.3.4
            capabilities: []
            """;

    /**
     * 返回平台基地址。
     *
     * @return 基地址
     */
    private String platformBaseUrl() {
        return "http://localhost:" + port;
    }

    /**
     * 构造经真实 HTTP 访问平台的注册中心客户端。
     *
     * @return 客户端
     */
    private AgentRegistryClient realRegistryClient() {
        return new HttpAgentRegistryClient(
                platformBaseUrl(),
                new RepositoryCredentials(
                        RepositoryCredentials.SOURCE_ENVIRONMENT, null, "real-platform-token"));
    }

    /**
     * 造一份制品包。
     *
     * @param directory 目标目录
     * @throws IOException 写文件失败时抛出
     */
    private static void writePackage(Path directory) throws IOException {
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("agent.yaml"), SPEC_YAML, StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("manifest.json"),
                "{\"agentName\":\"deployed-by-maven\",\"checksum\":\"abc\"}", StandardCharsets.UTF_8);
    }

    /**
     * 返回坐标对应的制品落地目录。
     *
     * <p><b>为什么从坐标推导</b>：groupId 是落地路径的唯一来源；
     * 写死路径段会让断言在 groupId 变更后与生产行为脱节。
     *
     * @param root 仓库根目录
     * @return 落地目录
     */
    private static Path artifactTargetOf(Path root) {
        String[] parts = COORDINATES.split(":");
        Path target = root;
        for (String groupPart : parts[0].split("\\.")) {
            target = target.resolve(groupPart);
        }
        return target.resolve(parts[1]).resolve(parts[2]);
    }

    @Test
    @DisplayName("8.8 deploy 真调平台：制品推送后，平台上能查到该智能体并可调用")
    void deployRegistersTheAgentInTheRealPlatform(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(repositoryRoot), realRegistryClient());

        AgentDeployer.DeployResult result = deployer.deploy(new AgentDeployer.DeployRequest(
                packageDirectory, COORDINATES, AGENT_NAME, VERSION, SPEC_YAML, "team-a", "maven-plugin"));

        assertThat(result.registered().version()).isEqualTo(VERSION);
        // 落地路径从坐标推导 ——
        // 写死路径段时，一次 groupId 变更就会让断言与生产行为脱节，
        // 而症状是「文件确实推上去了，但断言说不在」，排查方向会被引偏。
        assertThat(artifactTargetOf(repositoryRoot).resolve("manifest.json"))
                .as("制品必须真的推到了制品仓库")
                .exists();

        // 从平台自己的出口复查 —— 不信被测对象自己的返回值。
        Optional<AgentVersion> current = realRegistryClient().currentVersion(AGENT_NAME);
        assertThat(current)
                .as("平台注册中心必须真的登记了该智能体")
                .isPresent();
        assertThat(current.orElseThrow().version()).isEqualTo(VERSION);
        assertThat(current.orElseThrow().specYaml()).isEqualTo(SPEC_YAML);
        assertThat(realRegistryClient().versions(AGENT_NAME)).hasSize(1);
    }

    @Test
    @DisplayName("8.8 制品仓库不可达时发布失败，真实平台上查不到该智能体（无半成品条目）")
    void anUnreachableRepositoryLeavesNoEntryInTheRealPlatform(@TempDir Path temp) throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path unreachable = temp.resolve("not-a-repository");
        assertThat(Files.exists(unreachable)).isFalse();

        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(unreachable), realRegistryClient());

        assertThatThrownBy(() -> deployer.deploy(new AgentDeployer.DeployRequest(
                packageDirectory, COORDINATES, AGENT_NAME, VERSION, SPEC_YAML, "team-a", "maven-plugin")))
                .as("制品仓库不可达时发布必须失败")
                .isInstanceOf(DeployException.class);

        // 真实平台的查询接口：查不到该智能体 —— 这就是 8.8 的核心验收句。
        assertThat(realRegistryClient().currentVersion(AGENT_NAME))
                .as("平台注册中心查不到该智能体 —— 不得出现半成品条目")
                .isEmpty();
        List<AgentVersion> versions = realRegistryClient().versions(AGENT_NAME);
        assertThat(versions)
                .as("平台注册中心里不得有任何该智能体的版本条目")
                .isEmpty();
    }

    @Test
    @DisplayName("8.8 平台不可达时发布失败，且已推送的制品被撤销")
    void anUnreachablePlatformFailsTheDeployAndRemovesThePushedArtifact(@TempDir Path temp)
            throws IOException {
        Path packageDirectory = temp.resolve("agent-package");
        writePackage(packageDirectory);
        Path repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        // 指向一个没人监听的端口 —— 这就是「平台不可达」的真实形态。
        HttpAgentRegistryClient unreachableClient = new HttpAgentRegistryClient(
                "http://localhost:1", new RepositoryCredentials(
                        RepositoryCredentials.SOURCE_ENVIRONMENT, null, "token"));
        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(repositoryRoot), unreachableClient);

        assertThatThrownBy(() -> deployer.deploy(new AgentDeployer.DeployRequest(
                packageDirectory, COORDINATES, AGENT_NAME, VERSION, SPEC_YAML, "team-a", "maven-plugin")))
                .as("平台不可达时发布必须失败")
                .isInstanceOf(DeployException.class)
                .hasMessageContaining("平台注册中心未登记该智能体");

        assertThat(new LocalDirectoryArtifactRepository(repositoryRoot).contains(COORDINATES))
                .as("登记失败时已推送的制品必须被撤销")
                .isFalse();
    }
}
