package io.github.itaudio.agentplatform.config;

import java.util.List;

/**
 * 配置契约的<b>派生投影</b> —— 把 {@link ScaffoldConfig} 投影成三方各自需要的那一小块。
 *
 * <p><b>为什么要有投影层</b>：
 * Archetype 需要「坐标 + 包名 + 默认能力集合」，Plugin 需要「坐标 + 仓库地址 + 平台地址」。
 * 若三方各自从 {@link ScaffoldConfig} 里东取一段、西取一段，
 * 就会出现「Archetype 取 {@code coordinates.groupId}、
 * Plugin 取 {@code coordinates.groupId()}"这种看似相同、实则可能取错的写法，
 * 也无法证明「三方读同一份配置产出相同结果」。
 *
 * <p><b>本层是三方共用的<b>唯一</b>派生入口</b>：
 * Archetype 与 Plugin 都从这里取派生值，
 * 于是「同一份配置 ⇒ 同一组派生值」成为结构性事实，
 * 而不是需要各自测试去凑的巧合。
 *
 * <p><b>零技术栈</b>：只返回 JDK 类型与平台自身的类型。
 */
public final class ScaffoldConfigProjection {

    private final ScaffoldConfig config;

    /**
     * 构造投影。
     *
     * @param config 配置契约
     */
    public ScaffoldConfigProjection(ScaffoldConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("配置契约不能为空");
        }
        this.config = config;
    }

    /**
     * 返回组织标识 —— 制品坐标的 groupId 根。
     *
     * @return groupId
     */
    public String groupId() {
        return config.coordinates().groupId();
    }

    /**
     * 返回制品标识前缀。
     *
     * @return artifactId 前缀
     */
    public String artifactIdPrefix() {
        return config.coordinates().artifactIdPrefix();
    }

    /**
     * 返回初始版本。
     *
     * @return 版本号
     */
    public String version() {
        return config.coordinates().version();
    }

    /**
     * 返回包名根。
     *
     * @return 包名根
     */
    public String packageRoot() {
        return config.coordinates().packageRoot();
    }

    /**
     * 返回 release 仓库地址。
     *
     * @return 仓库地址
     */
    public String nexusUrl() {
        return config.nexus().url();
    }

    /**
     * 返回 snapshot 仓库地址。
     *
     * @return 仓库地址
     */
    public String nexusSnapshotUrl() {
        return config.nexus().snapshotUrl();
    }

    /**
     * 返回 {@code settings.xml} 中的 server 标识。
     *
     * @return serverId
     */
    public String nexusServerId() {
        return config.nexus().serverId();
    }

    /**
     * 返回是否启用发布到制品仓库。
     *
     * @return 是否启用
     */
    public boolean nexusEnabled() {
        return config.nexus().nexusEnabled();
    }

    /**
     * 返回平台地址。
     *
     * @return 平台地址
     */
    public String platformBaseUrl() {
        return config.platform().baseUrl();
    }

    /**
     * 返回平台鉴权 token 的<b>环境变量名</b>。
     *
     * @return 环境变量名
     */
    public String platformTokenEnv() {
        return config.platform().tokenEnv();
    }

    /**
     * 返回默认模型标识。
     *
     * @return 模型标识
     */
    public String defaultModel() {
        return config.platform().defaultModel();
    }

    /**
     * 返回默认租户。
     *
     * @return 租户标识
     */
    public String defaultTenant() {
        return config.platform().effectiveTenant();
    }

    /**
     * 返回 OTLP 采集端点。
     *
     * @return 端点地址
     */
    public String otlpEndpoint() {
        return config.observability().otlpEndpoint();
    }

    /**
     * 返回服务名。
     *
     * @return 服务名
     */
    public String otelServiceName() {
        return config.observability().serviceName();
    }

    /**
     * 返回链路采样率。
     *
     * @return 采样率
     */
    public double otelSampleRatio() {
        return config.observability().effectiveSampleRatio();
    }

    /**
     * 返回默认启用的能力集合。
     *
     * @return 能力标识列表
     */
    public List<String> defaultCapabilities() {
        return config.capabilities();
    }

    /**
     * 返回 Archetype 的坐标 —— 由配置派生的 Archetype 制品坐标。
     *
     * <p>Archetype 制品坐标 = {@code groupId:artifactIdPrefix-archetype:version}。
     *
     * @return Archetype 坐标
     */
    public Coordinates archetypeCoordinates() {
        return new Coordinates(groupId(), artifactIdPrefix() + "-archetype", version());
    }

    /**
     * 制品坐标。
     *
     * @param groupId 组织标识
     * @param artifactId 制品标识
     * @param version 版本
     */
    public record Coordinates(String groupId, String artifactId, String version) {
    }
}
