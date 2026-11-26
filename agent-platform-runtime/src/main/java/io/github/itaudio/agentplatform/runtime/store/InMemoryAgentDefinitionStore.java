package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentDefinition;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 进程内智能体定义存储 —— 本期默认的 {@link AgentDefinitionStore} 实现。
 *
 * <p><b>租户过滤在这一层强制注入</b>：所有读操作都经 {@link TenantFilter}
 * 取得当前租户并据此过滤；写操作则把当前租户<b>写入</b>记录 ——
 * 业务代码既不能指定租户，也不能绕过过滤。
 *
 * <p><b>唯一性约束</b>：键为 {@code (tenantId, name)} ——
 * 同租户下名称唯一，不同租户可同名。
 * 这与数据库实现中「tenant_id 参与唯一约束」完全等价。
 */
public final class InMemoryAgentDefinitionStore implements AgentDefinitionStore {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 「租户|名称」 → 定义。保持插入顺序，便于稳定列举。 */
    private final Map<String, AgentDefinition> definitions = new LinkedHashMap<>();

    /**
     * 构造存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryAgentDefinitionStore(TenantFilter tenantFilter) {
        this.tenantFilter = tenantFilter;
    }

    @Override
    public synchronized Optional<AgentDefinition> save(AgentDefinition definition) {
        String tenantId = tenantFilter.currentTenant();
        // 强制注入：调用方给的租户标识一律以当前上下文为准。
        AgentDefinition scoped = new AgentDefinition(
                tenantId, definition.name(), definition.owner(), definition.createdAt());
        return Optional.ofNullable(definitions.put(key(tenantId, scoped.name()), scoped));
    }

    @Override
    public synchronized Optional<AgentDefinition> findByName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(definitions.get(key(tenantFilter.currentTenant(), name)));
    }

    @Override
    public synchronized List<AgentDefinition> listAll() {
        String tenantId = tenantFilter.currentTenant();
        List<AgentDefinition> result = new ArrayList<>();
        for (AgentDefinition definition : definitions.values()) {
            if (tenantId.equals(definition.tenantId())) {
                result.add(definition);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public synchronized boolean deleteByName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        return definitions.remove(key(tenantFilter.currentTenant(), name)) != null;
    }

    /**
     * 构造唯一键。
     *
     * @param tenantId 租户标识
     * @param name     智能体名称
     * @return 唯一键
     */
    private static String key(String tenantId, String name) {
        return tenantId + "|" + name;
    }
}
