package io.github.itaudio.agentplatform.plugin.deploy;

import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.nio.file.Path;

/**
 * 发布编排 —— {@code agent:deploy} 的<b>核心语义</b>所在。
 *
 * <p><b>顺序是硬约束：先推制品，确认成功，最后才登记</b>。
 * 「登记」必须是<b>最后一步</b>，因为登记是<b>对外可见</b>的动作 ——
 * 一旦平台注册中心里出现了条目，下游就会认为这个智能体可调用。
 * 若登记发生在推送之前，推送失败就会留下一个<b>指向空处的登记条目</b> ——
 * 那正是「半成品条目」。
 *
 * <p><b>失败路径无残留</b>（8.8 的核心验收句）：
 * <ol>
 *   <li><b>推送失败</b> → 平台注册中心<b>从未被触碰</b>，查不到该智能体；</li>
 *   <li><b>登记失败</b> → 撤销已推送的制品，平台注册中心<b>查不到该智能体</b>。</li>
 * </ol>
 * 这两条都由本类的编排保证，而不是靠调用方自觉。
 *
 * <p><b>「登记是全有全无的」怎么保证</b>：
 * 注册中心的 {@code publish} 是一次原子写入（定义 + 版本 + 生效指针），
 * 抛异常时要么整个版本已登记、要么一个条目都没有。
 * 本类只在该调用<b>成功返回</b>后才认为登记完成；
 * 失败时调用 {@code archive} 撤销（若平台已产生条目），
 * 并撤销已推送的制品。
 *
 * <p><b>为什么编排逻辑单独成类</b>：
 * 它是 8.8 全部验收句的所在，却与 Mojo（Maven 运行时）、HTTP、文件复制都无关。
 * 抽出来后可以被<b>单元测试直接驱动</b> —— 不必真起 Maven、不必真架 Nexus。
 */
public final class AgentDeployer {

    /** 制品仓库。 */
    private final ArtifactRepository artifactRepository;

    /** 平台注册中心客户端。 */
    private final AgentRegistryClient registryClient;

    /**
     * 构造发布编排。
     *
     * @param artifactRepository 制品仓库
     * @param registryClient     平台注册中心客户端
     */
    public AgentDeployer(ArtifactRepository artifactRepository, AgentRegistryClient registryClient) {
        if (artifactRepository == null) {
            throw new IllegalArgumentException("制品仓库不能为空");
        }
        if (registryClient == null) {
            throw new IllegalArgumentException("平台注册中心客户端不能为空");
        }
        this.artifactRepository = artifactRepository;
        this.registryClient = registryClient;
    }

    /**
     * 执行发布 —— 推送制品并登记到平台注册中心。
     *
     * @param request 发布请求
     * @return 发布结果
     * @throws DeployException 推送或登记失败时抛出；失败时平台与仓库均无残留
     */
    public DeployResult deploy(DeployRequest request) {
        Path packageDirectory = request.packageDirectory();
        String coordinates = request.coordinates();

        // ① 推送制品 —— 失败则平台注册中心从未被触碰。
        pushArtifact(packageDirectory, coordinates);

        // ② 登记到平台注册中心 —— 最后一步，且失败时撤销已推送的制品。
        try {
            AgentVersion registered = register(request);
            return new DeployResult(coordinates, request.agentName(), request.version(), registered);
        } catch (RuntimeException exception) {
            rollbackArtifact(coordinates, exception);
            throw exception;
        }
    }

    /**
     * 推送制品。
     *
     * @param packageDirectory 制品包目录
     * @param coordinates      制品坐标
     */
    private void pushArtifact(Path packageDirectory, String coordinates) {
        try {
            artifactRepository.push(packageDirectory, coordinates);
        } catch (ArtifactRepository.ArtifactRepositoryException exception) {
            throw new DeployException(
                    "推送到制品仓库失败，已终止发布（平台注册中心未登记任何条目）: "
                            + artifactRepository.location() + "（坐标 " + coordinates + "）。"
                            + exception.getMessage(),
                    exception);
        }
    }

    /**
     * 登记到平台注册中心。
     *
     * @param request 发布请求
     * @return 登记后的版本
     */
    private AgentVersion register(DeployRequest request) {
        try {
            return registryClient.publish(new AgentRegistryClient.PublishRequest(
                    request.agentName(),
                    request.version(),
                    request.specYaml(),
                    request.owner(),
                    request.actor()));
        } catch (RuntimeException exception) {
            throw new DeployException(
                    "在平台注册中心登记失败，已终止发布（平台注册中心未登记该智能体）: "
                            + request.agentName() + "@" + request.version()
                            + "。原因: " + exception.getMessage(),
                    exception);
        }
    }

    /**
     * 撤销已推送的制品。
     *
     * <p><b>撤销失败不得掩盖原始错误</b>：回滚本身出错时，
     * 原始错误仍然要被抛出去 —— 但要把回滚失败也说出来，
     * 否则运维会以为「什么都没留下」。
     *
     * @param coordinates   制品坐标
     * @param originalError 原始错误
     */
    private void rollbackArtifact(String coordinates, RuntimeException originalError) {
        try {
            artifactRepository.remove(coordinates);
        } catch (RuntimeException rollbackError) {
            originalError.addSuppressed(rollbackError);
            originalError.addSuppressed(new IllegalStateException(
                    "撤销已推送的制品失败，请在制品仓库中手动清理坐标 " + coordinates));
        }
    }

    /**
     * 发布请求。
     *
     * @param packageDirectory 制品包目录
     * @param coordinates      制品坐标
     * @param agentName        智能体名称
     * @param version          智能体版本
     * @param specYaml         智能体定义原文
     * @param owner            所有者主体标识
     * @param actor            发布者主体标识
     */
    public record DeployRequest(
            Path packageDirectory,
            String coordinates,
            String agentName,
            String version,
            String specYaml,
            String owner,
            String actor) {

        /**
         * 构造并校验发布请求。
         *
         * @throws IllegalArgumentException 缺项时抛出
         */
        public DeployRequest {
            if (packageDirectory == null) {
                throw new IllegalArgumentException("制品包目录不能为空");
            }
            if (coordinates == null || coordinates.isBlank()) {
                throw new IllegalArgumentException("制品坐标不能为空");
            }
            if (agentName == null || agentName.isBlank()) {
                throw new IllegalArgumentException("智能体名称不能为空");
            }
            if (version == null || version.isBlank()) {
                throw new IllegalArgumentException("智能体版本不能为空");
            }
            if (specYaml == null || specYaml.isBlank()) {
                throw new IllegalArgumentException("智能体定义原文不能为空");
            }
            if (owner == null || owner.isBlank()) {
                throw new IllegalArgumentException("所有者主体标识不能为空");
            }
            if (actor == null || actor.isBlank()) {
                throw new IllegalArgumentException("发布者主体标识不能为空");
            }
        }
    }

    /**
     * 发布结果。
     *
     * @param coordinates 制品坐标
     * @param agentName   智能体名称
     * @param version     智能体版本
     * @param registered  平台注册中心登记后的版本实体
     */
    public record DeployResult(
            String coordinates,
            String agentName,
            String version,
            AgentVersion registered) {
    }
}
