package io.github.itaudio.agentplatform.runtime.tenant;

import io.github.itaudio.agentplatform.spi.governance.TenantResolver;

/**
 * 租户过滤守卫 —— 存储层的<b>强制注入点</b>。
 *
 * <p><b>核心不变式</b>：存储层的任何查询都<b>必须</b>经过本类取得租户标识。
 * 业务代码<b>没有</b>传入租户标识的机会 ——
 * 因此"业务代码未传租户时仍按当前上下文过滤"这条要求
 * 不是靠约定维持，而是靠<b>接口形状</b>维持：
 * 存储 SPI 的方法签名里压根没有租户参数。
 *
 * <p><b>为什么还要有这一层</b>：接口形状保证了"没有传错的机会"，
 * 但保证了"一定被过滤"还需要实现方<b>确实</b>调用了本类。
 * 本类把这一调用集中到一处，使实现方无法忘记。
 */
public final class TenantFilter {

    /** 租户解析器。 */
    private final TenantResolver resolver;

    /**
     * 构造租户过滤守卫。
     *
     * @param resolver 租户解析器
     */
    public TenantFilter(TenantResolver resolver) {
        if (resolver == null) {
            throw new IllegalArgumentException("租户解析器不能为空");
        }
        this.resolver = resolver;
    }

    /**
     * 返回当前上下文的租户标识。
     *
     * @return 租户标识
     * @throws IllegalStateException 解析器返回空标识时抛出
     */
    public String currentTenant() {
        String tenantId = resolver.currentTenant();
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalStateException("当前上下文的租户标识为空，拒绝执行未过滤的查询");
        }
        return tenantId;
    }

    /**
     * 判断给定记录是否属于当前租户。
     *
     * @param tenantId 记录的租户标识
     * @return 属于当前租户时为 {@code true}
     */
    public boolean inCurrentTenant(String tenantId) {
        return tenantId != null && tenantId.equals(currentTenant());
    }
}
