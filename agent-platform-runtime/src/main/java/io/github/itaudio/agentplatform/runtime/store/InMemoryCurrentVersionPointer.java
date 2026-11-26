package io.github.itaudio.agentplatform.runtime.store;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内「当前生效版本」指针存储 —— {@link CurrentVersionPointer} 的默认实现。
 *
 * <p><b>键含租户维度</b>：键为 {@code 租户|智能体名称}，
 * 与 {@link InMemoryAgentVersionStore#key} 的复合键同构。
 * 若指针只按智能体名分键，两个租户持有同名智能体时，
 * 一方的发布或归档会清掉另一方的生效版本指针。
 *
 * <p><b>租户过滤强制注入</b>：所有读写按当前上下文过滤 ——
 * 业务代码没有传入租户标识的机会。
 */
public final class InMemoryCurrentVersionPointer implements CurrentVersionPointer {

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 「租户|智能体名称」 → 当前生效版本号。 */
    private final Map<String, String> pointers = new ConcurrentHashMap<>();

    /**
     * 构造指针存储。
     *
     * @param tenantFilter 租户过滤守卫
     */
    public InMemoryCurrentVersionPointer(TenantFilter tenantFilter) {
        if (tenantFilter == null) {
            throw new IllegalArgumentException("租户过滤守卫不能为空");
        }
        this.tenantFilter = tenantFilter;
    }

    @Override
    public void set(String agentName, String version) {
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        pointers.put(key(tenantFilter.currentTenant(), agentName), version);
    }

    @Override
    public Optional<String> get(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(pointers.get(key(tenantFilter.currentTenant(), agentName)));
    }

    @Override
    public void remove(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return;
        }
        pointers.remove(key(tenantFilter.currentTenant(), agentName));
    }

    /**
     * 构造唯一键。
     *
     * @param tenantId  租户标识
     * @param agentName 智能体名称
     * @return 唯一键
     */
    private static String key(String tenantId, String agentName) {
        return tenantId + "|" + agentName;
    }
}
