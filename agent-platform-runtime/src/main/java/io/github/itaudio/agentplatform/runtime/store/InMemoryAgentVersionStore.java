package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 进程内智能体版本存储 —— 本期默认的 {@link AgentVersionStore} 实现。
 *
 * <p><b>同名称多版本共存</b>：键为 {@code (tenantId, agentName, version)} ——
 * 发布新版本不覆盖旧版本，旧版本始终可查。
 *
 * <p><b>租户过滤强制注入</b>：所有读操作按当前上下文过滤。
 */
public final class InMemoryAgentVersionStore implements AgentVersionStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 「租户|名称|版本」 → 版本实体。 */
    private final Map<String, AgentVersion> versions = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryAgentVersionStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized Optional<AgentVersion> save(AgentVersion version) {
        String tenantId = tenantFilter.currentTenant();
        AgentVersion scoped = new AgentVersion(
                tenantId, version.agentName(), version.version(), version.specYaml(),
                version.publishedBy(), version.publishedAt(), version.archived());
        return Optional.ofNullable(versions.put(key(tenantId, scoped.agentName(), scoped.version()), scoped));
    }

    @Override
    public synchronized Optional<AgentVersion> find(String agentName, String version) {
        if (agentName == null || agentName.isBlank() || version == null || version.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(
                versions.get(key(tenantFilter.currentTenant(), agentName, version)));
    }

    @Override
    public synchronized List<AgentVersion> listByAgent(String agentName) {
        String tenantId = tenantFilter.currentTenant();
        List<AgentVersion> result = new ArrayList<>();
        for (AgentVersion version : versions.values()) {
            if (tenantId.equals(version.tenantId()) && version.agentName().equals(agentName)) {
                result.add(version);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized List<AgentVersion> listActive(String agentName) {
        List<AgentVersion> result = new ArrayList<>();
        for (AgentVersion version : listByAgent(agentName)) {
            if (!version.archived()) {
                result.add(version);
            }
        }
        return List.copyOf(result);
    }

    /**
     * 构造唯一键。
     *
     * @param tenantId  租户标识
     * @param agentName 智能体名称
     * @param version   版本号
     * @return 唯一键
     */
    private static String key(String tenantId, String agentName, String version) {
        return tenantId + "|" + agentName + "|" + version;
    }
}
