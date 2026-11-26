package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.spi.governance.TenantResolver;

/**
 * 默认能力装配的部署选项 —— 决定「本地跑」与「生产跑」的差异。
 *
 * <p><b>为什么需要它</b>：
 * 默认装配里唯一带环境差异的是三件事 ——
 * 技能资源根目录、记忆归属主体、沙箱后端选择。
 * 若把它们写死在 wiring 里，「本地调试」与「生产部署」只能二选一，
 * 而它们恰恰<b>必须</b>能各自配置。
 *
 * <p><b>沙箱后端仍由部署侧决定</b>：
 * 本选项只影响<b>装配期</b>用哪个后端实现，
 * <b>不影响</b>智能体定义与策略对象 ——
 * 后端标识在任何一处都不出现在定义里（spec 硬约束）。
 *
 * <p><b>不可变</b>：本类是不可变值对象，构造后不可变。
 */
public final class DefaultCapabilityWiringOptions {

    /** 默认的租户标识。 */
    private static final String DEFAULT_TENANT_ID = "default";

    /** 技能资源根目录。 */
    private final String skillsRoot;

    /** 记忆归属主体标识。 */
    private final String memoryOwnerKey;

    /** 租户解析器。 */
    private final TenantResolver tenantResolver;

    /** 沙箱后端选择器。 */
    private final DefaultCapabilityWiring.SandboxBackendSelector sandboxBackendSelector;

    /**
     * 构造部署选项。
     *
     * @param skillsRoot            技能资源根目录；不可为空白
     * @param memoryOwnerKey        记忆归属主体标识；不可为空白
     * @param tenantResolver        租户解析器；不可为 {@code null}
     * @param sandboxBackendSelector 沙箱后端选择器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public DefaultCapabilityWiringOptions(
            String skillsRoot,
            String memoryOwnerKey,
            TenantResolver tenantResolver,
            DefaultCapabilityWiring.SandboxBackendSelector sandboxBackendSelector) {
        if (skillsRoot == null || skillsRoot.isBlank()) {
            throw new IllegalArgumentException("技能资源根目录不能为空");
        }
        if (memoryOwnerKey == null || memoryOwnerKey.isBlank()) {
            throw new IllegalArgumentException("记忆归属主体标识不能为空");
        }
        if (tenantResolver == null) {
            throw new IllegalArgumentException("租户解析器不能为空");
        }
        if (sandboxBackendSelector == null) {
            throw new IllegalArgumentException("沙箱后端选择器不能为空");
        }
        this.skillsRoot = skillsRoot.trim();
        this.memoryOwnerKey = memoryOwnerKey.trim();
        this.tenantResolver = tenantResolver;
        this.sandboxBackendSelector = sandboxBackendSelector;
    }

    /**
     * 返回默认的部署选项。
     *
     * <p>技能目录指向工程的 {@code src/main/resources/skills}；
     * 租户为单租户默认租户；
     * 沙箱后端按<b>可用性自动探测</b>选择。
     *
     * @return 默认部署选项
     */
    public static DefaultCapabilityWiringOptions defaults() {
        return new DefaultCapabilityWiringOptions(
                DefaultCapabilityWiring.DEFAULT_SKILLS_ROOT,
                DefaultCapabilityWiring.DEFAULT_MEMORY_OWNER_KEY,
                new FixedTenantResolver(DEFAULT_TENANT_ID),
                DefaultCapabilityWiring::selectSandboxBackend);
    }

    /**
     * 返回技能资源根目录。
     *
     * @return 技能资源根目录
     */
    public String skillsRoot() {
        return skillsRoot;
    }

    /**
     * 返回记忆归属主体标识。
     *
     * @return 记忆归属主体标识
     */
    public String memoryOwnerKey() {
        return memoryOwnerKey;
    }

    /**
     * 返回租户解析器。
     *
     * @return 租户解析器
     */
    public TenantResolver tenantResolver() {
        return tenantResolver;
    }

    /**
     * 返回沙箱后端选择器。
     *
     * @return 沙箱后端选择器
     */
    public DefaultCapabilityWiring.SandboxBackendSelector sandboxBackendSelector() {
        return sandboxBackendSelector;
    }

    /**
     * 固定租户解析器 —— 单租户部署下的最小实现。
     *
     * <p><b>为什么 core 里要有它</b>：
     * runtime 模块的 {@code DefaultTenantResolver} 与本类行为等价，
     * 但 <b>runtime 依赖 core</b>，core 无法反向引用 runtime。
     * {@code TenantResolver} 本身在 spi 层，
     * 因此 core 直接实现它是合规的（core 依赖 spi）。
     *
     * <p><b>它被刻意做成私有</b>：不新增公共 API，
     * 需要多租户时由部署侧传入自己的 {@code TenantResolver}。
     */
    private static final class FixedTenantResolver implements TenantResolver {

        /** 租户标识。 */
        private final String tenantId;

        /**
         * 构造固定租户解析器。
         *
         * @param tenantId 租户标识；不可为空白
         */
        FixedTenantResolver(String tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public String currentTenant() {
            return tenantId;
        }
    }
}
