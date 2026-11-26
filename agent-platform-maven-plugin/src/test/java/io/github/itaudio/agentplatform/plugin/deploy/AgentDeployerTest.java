package io.github.itaudio.agentplatform.plugin.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code agent:deploy} 发布编排的测试 —— tasks.md 8.8 的验收句。
 *
 * <p><b>核心验收句</b>：「验证制品仓库不可达时发布失败且平台不出现半成品条目」。
 * 本测试把这句话拆成三条可断言的机制：
 * <ol>
 *   <li><b>推送失败 → 平台注册中心从未被触碰</b>（查不到该智能体）；</li>
 *   <li><b>登记失败 → 撤销已推送的制品，且平台注册中心查不到该智能体</b>；</li>
 *   <li><b>成功 → 制品落地 + 平台登记为可调用智能体</b>。</li>
 * </ol>
 *
 * <p><b>断言的是 deploy 本身的行为</b>，不是底层推送函数：
 * 每条断言都从<b>注册中心</b>与<b>制品仓库</b>这两个<b>对外可见的出口</b>读状态，
 * 而不是去调被测对象的内部方法。
 */
class AgentDeployerTest {

    /** 智能体名称。 */
    private static final String AGENT_NAME = "demo-agent";

    /** 智能体版本。 */
    private static final String VERSION = "1.0.0";

    /** 制品坐标。 */
    private static final String COORDINATES = "io.github.itaudio:demo-agent:1.0.0";

    /** 定义原文。 */
    private static final String SPEC_YAML = "apiVersion: v1\nmetadata:\n  name: demo-agent\n";

    /** 注册中心状态 —— 记录被登记的条目。 */
    private RecordingRegistryClient registryClient;

    /** 制品包目录。 */
    private Path packageDirectory;

    /** 制品仓库根目录。 */
    private Path repositoryRoot;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp(@TempDir Path temp) throws IOException {
        registryClient = new RecordingRegistryClient();
        repositoryRoot = temp.resolve("repository");
        Files.createDirectories(repositoryRoot);

        packageDirectory = temp.resolve("agent-package");
        Files.createDirectories(packageDirectory);
        Files.writeString(packageDirectory.resolve("agent.yaml"), SPEC_YAML, StandardCharsets.UTF_8);
        Files.writeString(packageDirectory.resolve("manifest.json"), "{\"agentName\":\"demo-agent\"}",
                StandardCharsets.UTF_8);
    }

    /**
     * 构造发布请求。
     *
     * @return 请求
     */
    private AgentDeployer.DeployRequest request() {
        return new AgentDeployer.DeployRequest(
                packageDirectory, COORDINATES, AGENT_NAME, VERSION, SPEC_YAML, "team-a", "maven-plugin");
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
    @DisplayName("8.8 发布成功：制品落地且平台注册中心登记为可调用智能体")
    void aSuccessfulDeployPushesTheArtifactAndRegistersTheAgent(@TempDir Path temp) {
        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(repositoryRoot), registryClient);

        AgentDeployer.DeployResult result = deployer.deploy(request());

        assertThat(result.coordinates()).isEqualTo(COORDINATES);
        // 落地路径从坐标推导 ——
        // 写死路径段时，一次 groupId 变更就会让断言与生产行为脱节，
        // 而症状是「文件确实推上去了，但断言说不在」，排查方向会被引偏。
        assertThat(artifactTargetOf(repositoryRoot).resolve("manifest.json"))
                .as("制品必须真的推到了制品仓库")
                .exists();
        assertThat(registryClient.publishedVersions())
                .as("平台注册中心必须真的登记了该智能体")
                .containsExactly(AGENT_NAME + "@" + VERSION);
        assertThat(registryClient.currentVersionOf(AGENT_NAME))
                .as("登记后该智能体在平台上可调用")
                .isPresent();
    }

    @Test
    @DisplayName("8.8 制品仓库不可达时发布失败，平台注册中心查不到该智能体（无半成品条目）")
    void anUnreachableRepositoryFailsTheDeployAndLeavesNoEntryInTheRegistry(@TempDir Path temp)
            throws IOException {
        // 仓库地址指向一个不存在的目录 —— 这就是「制品仓库不可达」的真实形态。
        Path unreachable = temp.resolve("not-a-repository");
        assertThat(Files.exists(unreachable)).isFalse();

        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(unreachable), registryClient);

        assertThatThrownBy(() -> deployer.deploy(request()))
                .as("制品仓库不可达时发布必须失败")
                .isInstanceOf(DeployException.class)
                .hasMessageContaining("平台注册中心未登记任何条目");

        assertThat(registryClient.publishedVersions())
                .as("制品仓库不可达时，平台注册中心不得出现半成品条目")
                .isEmpty();
        assertThat(registryClient.currentVersionOf(AGENT_NAME))
                .as("平台注册中心查不到该智能体")
                .isEmpty();
    }

    @Test
    @DisplayName("8.8 平台登记失败时撤销已推送的制品，平台注册中心查不到该智能体（无半成品条目）")
    void aFailedRegistrationRemovesThePushedArtifactAndLeavesNoEntryInTheRegistry() {
        registryClient.failNextPublishWith(new IllegalStateException("平台内部错误"));
        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(repositoryRoot), registryClient);

        assertThatThrownBy(() -> deployer.deploy(request()))
                .as("登记失败必须让发布失败")
                .isInstanceOf(DeployException.class)
                .hasMessageContaining("平台注册中心未登记该智能体");

        assertThat(registryClient.currentVersionOf(AGENT_NAME))
                .as("平台注册中心查不到该智能体")
                .isEmpty();
        assertThat(new LocalDirectoryArtifactRepository(repositoryRoot).contains(COORDINATES))
                .as("登记失败时已推送的制品必须被撤销")
                .isFalse();
    }

    @Test
    @DisplayName("8.8 登记是先于登记完成才成立的 —— 推送失败时平台从未被调用")
    void theRegistryIsNeverTouchedWhenThePushFails(@TempDir Path temp) {
        Path unreachable = temp.resolve("not-a-repository");
        AgentDeployer deployer = new AgentDeployer(
                new LocalDirectoryArtifactRepository(unreachable), registryClient);

        assertThatThrownBy(() -> deployer.deploy(request()))
                .isInstanceOf(DeployException.class);

        assertThat(registryClient.publishCallCount())
                .as("推送失败时平台注册中心一次都不该被调用")
                .isZero();
    }

    @Test
    @DisplayName("8.8 登记发生在推送之后 —— 顺序是硬约束")
    void theRegistrationHappensAfterThePush() {
        List<String> calls = new ArrayList<>();
        ArtifactRepository recordingRepository = new OrderRecordingRepository(
                new LocalDirectoryArtifactRepository(repositoryRoot), calls);
        AgentRegistryClient orderRecordingClient = new OrderRecordingRegistryClient(registryClient, calls);

        AgentDeployer deployer = new AgentDeployer(recordingRepository, orderRecordingClient);
        deployer.deploy(request());

        assertThat(calls)
                .as("推送必须发生在登记之前")
                .containsExactly("push", "publish");
    }

    @Test
    @DisplayName("8.8 撤销失败也不掩盖原始错误 —— 原始错误仍被抛出且带补充说明")
    void aFailedRollbackDoesNotMaskTheOriginalError() {
        registryClient.failNextPublishWith(new IllegalStateException("平台内部错误"));
        AgentDeployer deployer = new AgentDeployer(new ArtifactRepository() {
            @Override
            public void push(Path directory, String coordinates) {
                // 推送成功。
            }

            @Override
            public void remove(String coordinates) {
                throw new ArtifactRepository.ArtifactRepositoryException("撤销失败：仓库只读");
            }

            @Override
            public boolean contains(String coordinates) {
                return false;
            }

            @Override
            public String location() {
                return "只读仓库";
            }
        }, registryClient);

        assertThatThrownBy(() -> deployer.deploy(request()))
                .isInstanceOf(DeployException.class)
                .hasMessageContaining("平台注册中心未登记该智能体")
                .satisfies(thrown -> assertThat(thrown.getSuppressed()).isNotEmpty());
    }

    /**
     * 记录调用顺序的制品仓库包装。
     */
    private static final class OrderRecordingRepository implements ArtifactRepository {

        /** 被包装的仓库。 */
        private final ArtifactRepository delegate;

        /** 调用记录。 */
        private final List<String> calls;

        /**
         * 构造包装。
         *
         * @param delegate 被包装的仓库
         * @param calls    调用记录
         */
        OrderRecordingRepository(ArtifactRepository delegate, List<String> calls) {
            this.delegate = delegate;
            this.calls = calls;
        }

        @Override
        public void push(Path packageDirectory, String coordinates) {
            calls.add("push");
            delegate.push(packageDirectory, coordinates);
        }

        @Override
        public void remove(String coordinates) {
            calls.add("remove");
            delegate.remove(coordinates);
        }

        @Override
        public boolean contains(String coordinates) {
            return delegate.contains(coordinates);
        }

        @Override
        public String location() {
            return delegate.location();
        }
    }

    /**
     * 记录调用顺序的注册中心客户端包装。
     */
    private static final class OrderRecordingRegistryClient implements AgentRegistryClient {

        /** 被包装的客户端。 */
        private final AgentRegistryClient delegate;

        /** 调用记录。 */
        private final List<String> calls;

        /**
         * 构造包装。
         *
         * @param delegate 被包装的客户端
         * @param calls    调用记录
         */
        OrderRecordingRegistryClient(AgentRegistryClient delegate, List<String> calls) {
            this.delegate = delegate;
            this.calls = calls;
        }

        @Override
        public AgentVersion publish(PublishRequest request) {
            calls.add("publish");
            return delegate.publish(request);
        }

        @Override
        public AgentVersion rollback(String agentName, String version, String actor) {
            return delegate.rollback(agentName, version, actor);
        }

        @Override
        public AgentVersion archive(String agentName, String version, String actor) {
            return delegate.archive(agentName, version, actor);
        }

        @Override
        public List<AgentVersion> versions(String agentName) {
            return delegate.versions(agentName);
        }

        @Override
        public Optional<AgentVersion> currentVersion(String agentName) {
            return delegate.currentVersion(agentName);
        }

        @Override
        public AgentShare share(String agentName, String version, String grantee, String actor) {
            return delegate.share(agentName, version, grantee, actor);
        }
    }

    /**
     * 记录登记状态的注册中心客户端 —— 扮演「平台注册中心」这一外部系统。
     *
     * <p><b>它只实现 SPI 契约</b>，与生产实现（{@code LocalAgentRegistryClient}）
     * 同形 —— 插件侧依赖的是接口，因此测试里换实现不需要改插件代码。
     */
    private static final class RecordingRegistryClient implements AgentRegistryClient {

        /** 已登记的版本。 */
        private final Map<String, AgentVersion> published = new LinkedHashMap<>();

        /** 下一次 publish 要抛出的异常。 */
        private RuntimeException nextPublishFailure;

        /** publish 调用次数。 */
        private int publishCallCount;

        @Override
        public AgentVersion publish(PublishRequest request) {
            publishCallCount++;
            if (nextPublishFailure != null) {
                RuntimeException failure = nextPublishFailure;
                nextPublishFailure = null;
                throw failure;
            }
            AgentVersion version = new AgentVersion(
                    "default", request.agentName(), request.version(), request.specYaml(),
                    request.actor(), Instant.parse("2026-11-12T00:00:00Z"), false);
            published.put(request.agentName() + "@" + request.version(), version);
            return version;
        }

        @Override
        public AgentVersion rollback(String agentName, String version, String actor) {
            throw new UnsupportedOperationException("测试夹具不实现回滚");
        }

        @Override
        public AgentVersion archive(String agentName, String version, String actor) {
            throw new UnsupportedOperationException("测试夹具不实现归档");
        }

        @Override
        public List<AgentVersion> versions(String agentName) {
            List<AgentVersion> result = new ArrayList<>();
            for (AgentVersion version : published.values()) {
                if (version.agentName().equals(agentName)) {
                    result.add(version);
                }
            }
            return List.copyOf(result);
        }

        @Override
        public Optional<AgentVersion> currentVersion(String agentName) {
            return versions(agentName).stream().findFirst();
        }

        @Override
        public AgentShare share(String agentName, String version, String grantee, String actor) {
            throw new UnsupportedOperationException("测试夹具不实现共享");
        }

        /**
         * 让下一次 publish 失败。
         *
         * @param failure 异常
         */
        void failNextPublishWith(RuntimeException failure) {
            this.nextPublishFailure = failure;
        }

        /**
         * 返回已登记的版本标识列表。
         *
         * @return 列表
         */
        List<String> publishedVersions() {
            return List.copyOf(published.keySet());
        }

        /**
         * 返回当前生效版本。
         *
         * @param agentName 智能体名称
         * @return 版本；不存在时为空
         */
        Optional<AgentVersion> currentVersionOf(String agentName) {
            return currentVersion(agentName);
        }

        /**
         * 返回 publish 调用次数。
         *
         * @return 次数
         */
        int publishCallCount() {
            return publishCallCount;
        }
    }
}
