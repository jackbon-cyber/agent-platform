package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import java.util.List;
import java.util.Optional;

/**
 * 注册中心客户端的进程内实现 —— 供 Maven Plugin 等外部调用方使用。
 *
 * <p><b>为什么需要它</b>：{@code agent:deploy} goal 需要在构建期把制品登记到平台。
 * 本实现让构建机可以直接用平台提供的客户端完成登记，
 * <b>无需</b>插件自带 HTTP 客户端与序列化约定。
 *
 * <p><b>未来切到 REST 时插件代码不改</b>：生产环境若平台以服务形态部署，
 * 只需再提供一个基于 HTTP 的 {@link AgentRegistryClient} 实现，
 * 插件侧依赖的是接口而非本类。
 *
 * <p><b>零技术栈类型</b>：本实现只用 JDK 类型与平台契约类型。
 */
public final class LocalAgentRegistryClient implements AgentRegistryClient {

    /** 注册中心服务。 */
    private final AgentRegistryService registryService;

    /**
     * 构造客户端。
     *
     * @param registryService 注册中心服务
     */
    public LocalAgentRegistryClient(AgentRegistryService registryService) {
        this.registryService = registryService;
    }

    @Override
    public AgentVersion publish(PublishRequest request) {
        return registryService.publish(
                request.agentName(), request.version(), request.specYaml(),
                request.owner(), request.actor());
    }

    @Override
    public AgentVersion rollback(String agentName, String version, String actor) {
        return registryService.rollback(agentName, version, actor);
    }

    @Override
    public AgentVersion archive(String agentName, String version, String actor) {
        return registryService.archive(agentName, version, actor);
    }

    @Override
    public List<AgentVersion> versions(String agentName) {
        return registryService.versions(agentName);
    }

    @Override
    public Optional<AgentVersion> currentVersion(String agentName) {
        return registryService.currentVersion(agentName);
    }

    @Override
    public AgentShare share(String agentName, String version, String grantee, String actor) {
        return registryService.share(agentName, version, grantee, actor);
    }
}
