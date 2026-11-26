package io.github.itaudio.agentplatform.plugin;

import io.github.itaudio.agentplatform.config.ScaffoldConfigProjection;
import io.github.itaudio.agentplatform.plugin.deploy.AgentDeployer;
import io.github.itaudio.agentplatform.plugin.deploy.ArtifactRepository;
import io.github.itaudio.agentplatform.plugin.deploy.ArtifactRepositoryFactory;
import io.github.itaudio.agentplatform.plugin.deploy.DeployCredentialException;
import io.github.itaudio.agentplatform.plugin.deploy.DeployCredentialResolver;
import io.github.itaudio.agentplatform.plugin.deploy.DeployException;
import io.github.itaudio.agentplatform.plugin.deploy.HttpAgentRegistryClient;
import io.github.itaudio.agentplatform.plugin.deploy.HttpArtifactRepository;
import io.github.itaudio.agentplatform.plugin.deploy.RepositoryCredentials;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * {@code agent:deploy} —— 把制品包推送到制品仓库，并在平台注册中心登记为可调用智能体。
 *
 * <p><b>两步，且顺序是硬约束</b>：
 * <ol>
 *   <li><b>推送制品仓库</b> —— 把 {@code agent:package} 产出的制品包推上去；</li>
 *   <li><b>平台注册中心登记</b> —— 登记为可调用智能体。</li>
 * </ol>
 *
 * <p><b>为什么「登记」必须是最后一步</b>：
 * 登记是<b>对外可见</b>的动作 —— 平台注册中心里一旦出现条目，
 * 下游就会认为这个智能体可调用。若登记发生在推送之前，
 * 推送失败就会留下一个<b>指向空处的登记条目</b>，
 * 那正是 tasks.md 8.8 要防的「半成品条目」。
 *
 * <p><b>失败路径无残留</b>：
 * <ul>
 *   <li>推送失败 → 平台注册中心<b>从未被触碰</b>；</li>
 *   <li>登记失败 → <b>撤销</b>已推送的制品，平台注册中心<b>查不到该智能体</b>。</li>
 * </ul>
 * 两条都由 {@link AgentDeployer} 的编排保证 —— 不是靠调用方自觉。
 *
 * <p><b>凭据读取路径（8.9）</b>：
 * <ul>
 *   <li><b>环境变量</b>优先（{@code <SERVER_ID>_USERNAME} / {@code <SERVER_ID>_PASSWORD}，
 *       以及配置契约 {@code platform.tokenEnv} 指向的平台令牌）；</li>
 *   <li>其次是<b>本地构建配置</b>的 server 配置（{@code ~/.m2/settings.xml}）。</li>
 * </ul>
 * 两者都拿不到时<b>明确报错</b>，绝不静默用空凭据。
 *
 * <p><b>凭据绝不进制品包</b>：凭据只在构建进程的内存里活一次，
 * 不写入任何文件、不写入日志、不写入异常消息。
 */
@Mojo(
        name = "deploy",
        defaultPhase = LifecyclePhase.DEPLOY,
        requiresProject = true,
        threadSafe = true)
public final class DeployMojo extends AbstractMojo {

    /** 制品包输出目录（相对工程根目录）。 */
    @Parameter(property = "agent.packageDir", defaultValue = "target/agent-package")
    private String packageDir;

    /** 智能体定义文件（相对工程根目录）。 */
    @Parameter(property = "agent.specFile", defaultValue = "src/main/resources/agent.yaml")
    private String specFile;

    /** 工程根目录。 */
    @Parameter(defaultValue = "${project.basedir}", readonly = true)
    private File basedir;

    /** 当前工程。 */
    @Parameter(defaultValue = "${project}", readonly = true)
    private MavenProject project;

    /** 发布者主体标识 —— 写入平台审计记录。 */
    @Parameter(property = "agent.deployActor", defaultValue = "maven-plugin")
    private String deployActor;

    /** 所有者主体标识 —— 智能体的所有者。 */
    @Parameter(property = "agent.deployOwner", defaultValue = "")
    private String deployOwner;

    /**
     * 执行发布。
     *
     * @throws MojoFailureException 发布失败时抛出（平台与仓库均无残留）
     * @throws MojoExecutionException 读写失败时抛出
     */
    @Override
    public void execute() throws MojoFailureException, MojoExecutionException {
        Path packageDirectory = basedir.toPath().resolve(packageDir).normalize();
        if (!Files.isDirectory(packageDirectory)) {
            throw new MojoFailureException(
                    "制品包不存在，无法发布: " + packageDirectory
                            + "（请先执行 mvn agent:package）。"
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。");
        }

        ScaffoldConfigProjection projection = loadProjection();
        Path specPath = basedir.toPath().resolve(specFile).normalize();
        String specYaml = readSpec(specPath);

        ArtifactRepository repository = createArtifactRepository(projection);
        HttpAgentRegistryClient registryClient = createRegistryClient(projection);

        AgentDeployer deployer = new AgentDeployer(repository, registryClient);
        String coordinates = project.getGroupId() + ":" + project.getArtifactId()
                + ":" + project.getVersion();
        String agentName = project.getArtifactId();
        String version = project.getVersion();

        try {
            AgentDeployer.DeployResult result = deployer.deploy(new AgentDeployer.DeployRequest(
                    packageDirectory,
                    coordinates,
                    agentName,
                    version,
                    specYaml,
                    resolveOwner(projection),
                    deployActor));
            getLog().info("制品已推送到制品仓库: " + repository.location()
                    + "（坐标 " + result.coordinates() + "）");
            getLog().info("已在平台注册中心登记: " + result.agentName()
                    + "@" + result.version()
                    + "（当前生效版本 " + result.registered().version() + "）");
        } catch (DeployException | DeployCredentialException exception) {
            // 失败即构建失败 —— 绝不静默成功（R-T5-6 / R-T5-7）。
            throw new MojoFailureException(exception.getMessage(), exception);
        } catch (ArtifactRepository.ArtifactRepositoryException exception) {
            throw new MojoFailureException(
                    "推送到制品仓库失败，已终止发布（平台注册中心未登记任何条目）: "
                            + exception.getMessage(),
                    exception);
        } catch (io.github.itaudio.agentplatform.plugin.deploy.RegistryUnavailableException exception) {
            throw new MojoFailureException(
                    "访问平台注册中心失败，已终止发布（平台注册中心未登记该智能体）: "
                            + exception.getMessage(),
                    exception);
        }
    }

    /**
     * 读取脚手架配置契约的派生投影。
     *
     * @return 投影
     * @throws MojoFailureException 配置缺失或非法时抛出
     */
    private ScaffoldConfigProjection loadProjection() throws MojoFailureException {
        try {
            return PluginConfig.fromProject(basedir.toPath()).projection();
        } catch (RuntimeException exception) {
            throw new MojoFailureException(
                    "未找到脚手架配置，无法确定制品仓库地址与平台地址: "
                            + exception.getMessage()
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。",
                    exception);
        }
    }

    /**
     * 创建制品仓库 —— 地址形态由工厂决定，凭据按形态的需要读取。
     *
     * <p><b>为什么凭据不是无条件解析的</b>：
     * 本地目录形态的仓库<b>没有鉴权机制</b> ——
     * 要求一份用不上的凭据，会把「把制品推到本机构建机共享目录」
     * 这条合法的内网构建路径挡在门外。
     * 因此凭据的解析交给工厂按形态触发：
     * 只有 HTTP 形态真的需要凭据时才会去读。
     *
     * @param projection 配置投影
     * @return 制品仓库
     * @throws MojoFailureException 仓库地址缺失或形态不支持时抛出
     */
    private ArtifactRepository createArtifactRepository(ScaffoldConfigProjection projection)
            throws MojoFailureException {
        String repositoryUrl = resolveRepositoryUrl(projection);
        ArtifactRepositoryFactory factory = new ArtifactRepositoryFactory(
                () -> new HttpArtifactRepository(repositoryUrl, resolveRepositoryCredentials(projection)));
        try {
            return factory.create(repositoryUrl);
        } catch (ArtifactRepository.ArtifactRepositoryException exception) {
            throw new MojoFailureException(exception.getMessage(), exception);
        } catch (CredentialUnavailableException exception) {
            // <b>为什么要把凭据解析失败包成运行时异常再解包</b>：
            // 仓库的构造来源是一个 {@link java.util.function.Supplier} ——
            // 它的方法签名不允许抛受检异常。
            // 但「凭据缺失」必须以 Maven 的失败语义（{@link MojoFailureException}）呈现，
            // 否则用户看到的是一个看不懂的原始异常。
            // 这里包一层、解包时还原成原本的失败类型。
            throw new MojoFailureException(exception.getMessage(), exception);
        }
    }

    /**
     * 解析制品仓库的发布凭据 —— 只有需要鉴权的形态才会走到这里。
     *
     * @param projection 配置投影
     * @return 发布凭据
     * @throws CredentialUnavailableException 凭据不可用时抛出
     */
    private RepositoryCredentials resolveRepositoryCredentials(ScaffoldConfigProjection projection) {
        try {
            RepositoryCredentials credentials = new DeployCredentialResolver()
                    .resolveRepositoryCredentials(projection.nexusServerId());
            getLog().info("制品仓库发布凭据来源: " + credentials.describe());
            return credentials;
        } catch (DeployCredentialException exception) {
            throw new CredentialUnavailableException(
                    exception.getMessage()
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。",
                    exception);
        }
    }

    /**
     * 凭据不可用 —— 在 {@link java.util.function.Supplier} 的边界上传递失败。
     *
     * <p><b>为什么需要这一层</b>：仓库的构造来源是 {@link Supplier}，
     * 它的方法签名不允许抛受检异常；而「凭据缺失」必须以
     * {@link MojoFailureException} 的语义呈现给 Maven 用户。
     * 这一层把受检失败包成运行时失败，由调用点还原。
     */
    private static final class CredentialUnavailableException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * 构造异常。
         *
         * @param message 错误说明
         * @param cause   底层原因
         */
        CredentialUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * 创建平台注册中心客户端 —— 走真实 HTTP 通道。
     *
     * @param projection 配置投影
     * @return 注册中心客户端
     * @throws MojoFailureException 平台地址缺失或凭据不可用时抛出
     */
    private HttpAgentRegistryClient createRegistryClient(ScaffoldConfigProjection projection)
            throws MojoFailureException {
        String baseUrl = projection.platformBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new MojoFailureException(
                    "未配置平台地址，无法登记到平台注册中心。"
                            + "请在 agent-platform-config.json 的 platform 段填写 baseUrl。"
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。");
        }
        try {
            RepositoryCredentials credentials =
                    new DeployCredentialResolver()
                            .resolvePlatformCredentials(projection.platformTokenEnv());
            getLog().info("平台鉴权凭据来源: " + credentials.describe());
            return new HttpAgentRegistryClient(baseUrl, credentials);
        } catch (DeployCredentialException exception) {
            throw new MojoFailureException(
                    exception.getMessage()
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。",
                    exception);
        }
    }

    /**
     * 解析制品仓库地址 —— 版本号含 {@code SNAPSHOT} 时用 snapshot 地址。
     *
     * @param projection 配置投影
     * @return 仓库地址
     */
    private String resolveRepositoryUrl(ScaffoldConfigProjection projection) {
        String snapshotUrl = projection.nexusSnapshotUrl();
        if (project.getVersion() != null && project.getVersion().endsWith("SNAPSHOT")
                && snapshotUrl != null && !snapshotUrl.isBlank()) {
            return snapshotUrl;
        }
        return projection.nexusUrl();
    }

    /**
     * 解析所有者主体标识。
     *
     * @param projection 配置投影
     * @return 所有者标识
     */
    private String resolveOwner(ScaffoldConfigProjection projection) {
        if (deployOwner != null && !deployOwner.isBlank()) {
            return deployOwner;
        }
        return projection.groupId();
    }

    /**
     * 读取智能体定义原文 —— 登记到平台注册中心的正是它。
     *
     * @param specPath 定义文件路径
     * @return 定义原文
     * @throws MojoFailureException 定义文件不存在或读不出来时抛出
     */
    private String readSpec(Path specPath) throws MojoFailureException {
        if (!Files.isRegularFile(specPath)) {
            throw new MojoFailureException(
                    "智能体定义文件不存在，无法登记到平台注册中心: " + specPath
                            + "（可用 -Dagent.specFile 指定其它路径）。"
                            + "本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。");
        }
        try {
            return Files.readString(specPath, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new MojoFailureException(
                    "读取智能体定义文件失败: " + specPath
                            + "。本次调用未向任何制品仓库推送，也未在平台注册中心登记任何条目。",
                    exception);
        }
    }

    /**
     * 制品包输出目录。
     *
     * @return 相对路径
     */
    String packageDir() {
        return packageDir;
    }

    /**
     * 工程根目录。
     *
     * @return 根目录
     */
    File basedir() {
        return basedir;
    }
}
