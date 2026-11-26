package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 进程内智能体共享关系存储 —— 本期默认的 {@link AgentShareStore} 实现。
 *
 * <p><b>共享关系被记录</b>：一条关系一经写入即成为持久记录，
 * 可按被授权主体反查，也可按智能体反查授权情况。
 *
 * <p><b>唯一性</b>：键为 {@code (tenantId, agentName, version, grantee)} ——
 * 重复共享同一关系视为更新（授权时间刷新）。
 */
public final class InMemoryAgentShareStore implements AgentShareStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 关系键 → 共享关系。 */
    private final Map<String, AgentShare> shares = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryAgentShareStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized void save(AgentShare share) {
        String tenantId = tenantFilter.currentTenant();
        AgentShare scoped = new AgentShare(
                tenantId, share.agentName(), share.version(), share.grantee(),
                share.grantedBy(), share.grantedAt());
        shares.put(key(tenantId, scoped.agentName(), scoped.version(), scoped.grantee()), scoped);
    }

    @Override
    public synchronized List<AgentShare> listByGrantee(String grantee) {
        if (grantee == null || grantee.isBlank()) {
            return List.of();
        }
        String tenantId = tenantFilter.currentTenant();
        List<AgentShare> result = new ArrayList<>();
        for (AgentShare share : shares.values()) {
            if (tenantId.equals(share.tenantId()) && share.grantee().equals(grantee)) {
                result.add(share);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized List<AgentShare> listByAgent(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return List.of();
        }
        String tenantId = tenantFilter.currentTenant();
        List<AgentShare> result = new ArrayList<>();
        for (AgentShare share : shares.values()) {
            if (tenantId.equals(share.tenantId()) && share.agentName().equals(agentName)) {
                result.add(share);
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
     * @param grantee   被授权主体标识
     * @return 唯一键
     */
    private static String key(String tenantId, String agentName, String version, String grantee) {
        return tenantId + "|" + agentName + "|" + version + "|" + grantee;
    }
}
