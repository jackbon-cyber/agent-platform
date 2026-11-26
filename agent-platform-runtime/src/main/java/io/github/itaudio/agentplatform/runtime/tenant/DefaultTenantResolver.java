package io.github.itaudio.agentplatform.runtime.tenant;

import io.github.itaudio.agentplatform.spi.governance.TenantResolver;

/**
 * 单租户默认租户解析器 —— 本期的默认实现。
 *
 * <p>返回配置中的固定租户标识 —— 这就是"单租户部署"这一阶段的语义：
 * 全部业务操作的行为与多租户契约<b>完全一致</b>
 * （每条记录都带租户标识、每次查询都按租户过滤），
 * 只是租户标识的取值恒定而已。
 *
 * <p><b>切换到多租户时</b>：换掉本实现（改为从网关令牌解析），
 * 业务代码<b>一行不改</b> —— 因为业务代码从来就没有租户参数。
 */
public final class DefaultTenantResolver implements TenantResolver {

    /** 默认租户标识。 */
    private final String tenantId;

    /**
     * 构造租户解析器。
     *
     * @param tenantId 默认租户标识
     * @throws IllegalArgumentException 租户标识缺失时抛出
     */
    public DefaultTenantResolver(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("默认租户标识不能为空");
        }
        this.tenantId = tenantId;
    }

    @Override
    public String currentTenant() {
        return tenantId;
    }
}
