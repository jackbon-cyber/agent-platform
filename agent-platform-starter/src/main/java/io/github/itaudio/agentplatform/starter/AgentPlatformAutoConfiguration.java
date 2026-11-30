package io.github.itaudio.agentplatform.starter;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiringOptions;
import io.github.itaudio.agentplatform.core.capability.loop.LoopGitPlatformRegistry;
import io.github.itaudio.agentplatform.core.capability.loop.LoopTaskTableRegistry;
import io.github.itaudio.agentplatform.core.capability.port.CapabilitySideTargets;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.starter.port.PortAssemblyProperties;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.session.SessionEventStream;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer;
import io.github.itaudio.agentplatform.runtime.store.InMemorySessionEventStore;
import io.github.itaudio.agentplatform.runtime.store.GovernanceAuditStoreRecorder;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 智能体平台 Starter 的自动配置。
 *
 * <p><b>业务工程引入 starter 即获得装配入口与配置约定</b>：
 * 引入依赖后无需写任何 {@code @Bean}，
 * {@link AgentRuntime}（运行时装配入口）与 {@link SessionManager}
 * （会话管理）即已就绪。
 *
 * <p><b>全部 Bean 都带 {@link ConditionalOnMissingBean}</b>：
 * 业务工程自己定义了同名 Bean 时，平台的默认实现<b>让位</b> ——
 * 这让业务方可以逐个替换平台的默认装配，而不必整体禁用自动配置。
 *
 * <p><b>配置约定</b>：前缀 {@code agent-platform}，
 * 键与 {@link AgentPlatformProperties} 一一对应，
 * 每个键都实际影响行为（无"登记了但不生效"的键）。
 */
@AutoConfiguration
@EnableConfigurationProperties(AgentPlatformProperties.class)
public class AgentPlatformAutoConfiguration {

    /**
     * 能力侧落点集合 —— 端口绑定阶段的写入目标。
     *
     * <p><b>为什么是字段而不是局部变量</b>：
     * 它必须与「闭环门面」共享同一个实例集合，
     * 否则绑定器写进去的注册表与门面读到的会是两个对象。
     */
    private final CapabilitySideTargets capabilitySideTargets = new CapabilitySideTargets();

    /**
     * 闭环任务表注册表 —— 端口绑定阶段的落点。
     *
     * <p><b>为什么注册表由 Starter 创建而不是闭环层</b>：
     * 部署级绑定在本类里，而绑定要往注册表里写、闭环门面从注册表里读。
     * 若注册表在闭环层的自动配置、绑定在 Starter 的自动配置，
     * 两者就分属两个自动配置 ——
     * 绑定与它写入的对象不再有「同一个类里的局部事实」这层保证，
     * 而要靠装配顺序维持一致性。
     * 把注册表放在<b>与绑定同一个自动配置</b>里，
     * 「谁写谁读」就是同一个类里的局部事实。
     *
     * <p><b>为什么闭环层不重复定义</b>：
     * 闭环层的门面与校验器通过<b>注入</b>拿到这两个注册表，
     * 因此无论它们由谁创建，容器里都只有一份。
     *
     * @return 闭环任务表注册表
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "agent-platform.loop",
            name = "enabled",
            havingValue = "true")
    public LoopTaskTableRegistry loopTaskTableRegistry() {
        return new LoopTaskTableRegistry();
    }

    /**
     * Git 平台注册表 —— 端口绑定阶段的落点。
     *
     * @return Git 平台注册表
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "agent-platform.loop",
            name = "enabled",
            havingValue = "true")
    public LoopGitPlatformRegistry loopGitPlatformRegistry() {
        return new LoopGitPlatformRegistry();
    }

    /**
     * 闭环的部署级端口绑定 —— 把两条闭环端口接到闭环落点。
     *
     * <p><b>为什么在启动时绑定</b>：
     * 闭环是<b>部署级</b>设施，与有没有装配智能体无关。
     * 若等到智能体装配时才绑定，
     * 那么「闭环是否接线」在启动后、装配前这段时间里<b>无法回答</b> ——
     * 而那恰恰是运维最先要问的问题。
     *
     * <p><b>为什么绑定失败要让启动失败</b>：
     * 闭环没接上时，它不会报错，只会<b>看起来在跑但什么都没交接</b> ——
     * 这是闭环最危险的失效模式。
     * 让启动失败，是把「静默空转」变成「明确报错」的唯一办法。
     *
     * <p><b>为什么只绑这两条端口</b>：
     * 其余端口服务于<b>某个能力</b>，由智能体装配期按需绑定；
     * 部署期把它们也解析一遍，会让「某个与闭环无关的端口不可用」
     * 变成闭环启动的阻塞项 —— 那是不该有的耦合。
     *
     * <p><b>为什么端口注册表是可选依赖</b>：
     * 未接入端口注册表时闭环无从选择实现 ——
     * 那时「闭环没接线」这个事实由校验器如实报告，而不是在这里假装成功。
     *
     * @param portRegistry        端口注册表；未提供表示不接入端口解析
     * @param portProperties      端口装配配置；未提供表示无部署侧显式配置
     * @param taskTableRegistry   闭环任务表注册表
     * @param gitPlatformRegistry Git 平台注册表
     * @return 部署级绑定结果
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "agent-platform.loop",
            name = "enabled",
            havingValue = "true")
    public List<PortResolution> loopDeploymentPortBindings(
            ObjectProvider<PortRegistry> portRegistry,
            ObjectProvider<PortAssemblyProperties> portProperties,
            LoopTaskTableRegistry taskTableRegistry,
            LoopGitPlatformRegistry gitPlatformRegistry) {
        PortRegistry registry = portRegistry.getIfAvailable();
        if (registry == null) {
            return List.of();
        }
        PortAssemblyProperties properties = portProperties.getIfAvailable();
        Map<String, String> explicitConfig =
                properties == null ? Map.of() : properties.explicitImplementations();
        return new io.github.itaudio.agentplatform.loop.LoopDeploymentPortBinder(
                registry, explicitConfig, taskTableRegistry, gitPlatformRegistry).bind();
    }

    /**
     * 时钟。
     *
     * @return UTC 时钟
     */
    @Bean
    @ConditionalOnMissingBean
    public Clock agentPlatformClock() {
        return Clock.systemUTC();
    }

    /**
     * 租户解析器 —— 单租户默认实现。
     *
     * <p>业务工程可自定义 {@link TenantResolver} Bean 覆盖它，
     * 从而在<b>不改业务代码</b>的前提下切换为多租户。
     *
     * @param properties 配置属性
     * @return 租户解析器
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantResolver agentPlatformTenantResolver(AgentPlatformProperties properties) {
        return new DefaultTenantResolver(properties.tenantIdOrDefault());
    }

    /**
     * 租户过滤守卫。
     *
     * @param tenantResolver 租户解析器
     * @return 租户过滤守卫
     */
    @Bean
    @ConditionalOnMissingBean
    public TenantFilter agentPlatformTenantFilter(TenantResolver tenantResolver) {
        return new TenantFilter(tenantResolver);
    }

    /**
     * 智能体定义存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 定义存储
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentDefinitionStore agentDefinitionStore(TenantFilter tenantFilter) {
        return new InMemoryAgentDefinitionStore(tenantFilter);
    }

    /**
     * 智能体版本存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 版本存储
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentVersionStore agentVersionStore(TenantFilter tenantFilter) {
        return new InMemoryAgentVersionStore(tenantFilter);
    }

    /**
     * 共享关系存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 共享关系存储
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentShareStore agentShareStore(TenantFilter tenantFilter) {
        return new InMemoryAgentShareStore(tenantFilter);
    }

    /**
     * 会话存储 —— 承载会话状态与轮次占用（并发控制）。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 会话存储
     */
    @Bean
    @ConditionalOnMissingBean
    public io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore agentSessionStore(
            TenantFilter tenantFilter) {
        return new io.github.itaudio.agentplatform.runtime.store.InMemoryAgentSessionStore(
                tenantFilter);
    }

    /**
     * 会话事件存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 事件存储
     */
    @Bean
    @ConditionalOnMissingBean
    public SessionEventStore sessionEventStore(TenantFilter tenantFilter) {
        return new InMemorySessionEventStore(tenantFilter);
    }

    /**
     * 审计事件存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 审计事件存储
     */
    @Bean
    @ConditionalOnMissingBean
    public AuditEventStore auditEventStore(TenantFilter tenantFilter) {
        return new InMemoryAuditEventStore(tenantFilter);
    }

    /**
     * 治理面审计出口 —— 运行期动作（工具调用、权限拒绝、运行成败）经此进入审计中心。
     *
     * <p>业务工程可自定义 {@link GovernanceAuditRecorder} Bean 覆盖它
     * （例如接外部审计系统）。
     *
     * @param auditEventStore 审计事件存储
     * @param tenantFilter    租户过滤守卫
     * @param clock           时钟
     * @return 治理面审计出口
     */
    @Bean
    @ConditionalOnMissingBean
    public GovernanceAuditRecorder governanceAuditRecorder(
            AuditEventStore auditEventStore, TenantFilter tenantFilter, Clock clock) {
        return new GovernanceAuditStoreRecorder(auditEventStore, tenantFilter, clock);
    }

    /**
     * 「当前生效版本」指针存储 —— 注册中心与运行时装配入口共享同一份事实。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 指针存储
     */
    @Bean
    @ConditionalOnMissingBean
    public CurrentVersionPointer currentVersionPointer(TenantFilter tenantFilter) {
        return new InMemoryCurrentVersionPointer(tenantFilter);
    }

    /**
     * 默认智能体 —— 由配置键 {@code agent-platform.agent-name} 与
     * {@code agent-platform.agent-version} 决定。
     *
     * <p><b>两个键都配置时才产出</b>：缺一个就不产出这个 Bean ——
     * 「配了却不生效」与「配了一半」都不该被静默接受。
     *
     * @param properties 配置属性
     * @return 默认智能体
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "agent-platform",
            name = {"agent-name", "agent-version"})
    public DefaultAgent defaultAgent(AgentPlatformProperties properties) {
        return new DefaultAgent(
                properties.agentNameOrDefault(), properties.agentVersionOrDefault());
    }

    /**
     * 会话事件流。
     *
     * @param properties 配置属性
     * @return 事件流
     */
    @Bean
    @ConditionalOnMissingBean
    public SessionEventStream sessionEventStream(AgentPlatformProperties properties) {
        return new SessionEventStream(properties.eventReplayLimitOrDefault());
    }

    /**
     * 调用端口的默认实现 —— <b>真实驱动框架智能体执行</b>。
     *
     * <p><b>为什么不再是「明确失败」的占位</b>：先前的默认实现
     * {@code UnboundAgentInvoker} 必然失败 —— 平台装配出的智能体从未真正执行过。
     * 默认实现应当是「能用的那个」。
     *
     * <p><b>业务方需要自定义时仍可覆盖</b>：{@code @ConditionalOnMissingBean}
     * 让业务方定义的 {@link AgentInvoker} Bean 优先，本实现只在业务方未定义时生效。
     *
     * @return 调用端口
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentInvoker agentInvoker() {
        return new io.github.itaudio.agentplatform.adapter.FrameworkAgentInvoker();
    }

    /**
     * 能力注册表。
     *
     * <p><b>默认能力已注册</b>：本 Bean 走
     * {@link DefaultCapabilityWiring} 注册平台已实现的能力 ——
     * 否则「声明了能力」与「装得上能力」之间缺一环，
     * 业务工程的定义会在装配期报「能力未注册」。
     *
     * <p><b>注册 ≠ 启用</b>：注册表里有全部能力，
     * 但装配时仍然只装配定义<b>显式声明过</b>的那几项。
     *
     * <p><b>接入端口注册表与部署配置</b>：
     * 端口注册表提供「有哪些端口实现可选」，
     * 部署配置提供「这个端口用哪个实现」——
     * 二者一起才让「后端选择来自部署配置」成立。
     * 两者都是<b>可选依赖</b>：
     * 未接入端口注册表时，定义若声明了端口选择会在装配期明确失败，
     * 而不是被无声吞掉。
     *
     * @param tenantResolver 租户解析器 —— 记忆作用域绑定到当前租户
     * @param portRegistry   端口注册表；未提供表示不接入端口解析
     * @param portProperties 端口装配配置；未提供表示无部署侧显式配置
     * @return 能力注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public DefaultCapabilityRegistry capabilityRegistry(
            TenantResolver tenantResolver,
            ObjectProvider<PortRegistry> portRegistry,
            ObjectProvider<PortAssemblyProperties> portProperties) {
        PortRegistry registry = portRegistry.getIfAvailable();
        PortAssemblyProperties properties = portProperties.getIfAvailable();
        Map<String, String> explicitConfig =
                properties == null ? Map.of() : properties.explicitImplementations();
        // 能力侧落点集合 —— 端口绑定阶段把解析出的实现写进这些注册表。
        // 它与能力注册表由同一个入口创建，两者是同一次装配的两半。
        DefaultCapabilityRegistry capabilityRegistry = registry == null
                ? DefaultCapabilityRegistry.withAdapterBuilder()
                : new DefaultCapabilityRegistry(
                        io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder::new,
                        registry,
                        explicitConfig,
                        null,
                        capabilitySideTargets,
                        // AI 网关工厂 —— 把端口选中的模型提供方组装成网关。
                        // 由部署侧决定网关的构造方式（降级事件记录到哪里）。
                        providers -> new io.github.itaudio.agentplatform.adapter.model.gateway
                                .AiGatewayAdapter(providers));
        DefaultCapabilityWiring.registerInto(
                capabilityRegistry,
                new DefaultCapabilityWiringOptions(
                        DefaultCapabilityWiring.DEFAULT_SKILLS_ROOT,
                        DefaultCapabilityWiring.DEFAULT_MEMORY_OWNER_KEY,
                        tenantResolver,
                        DefaultCapabilityWiring::selectSandboxBackend),
                capabilitySideTargets);
        // 闭环的两个部署级注册表由闭环层的自动配置创建，
        // 并以 Bean 形式注入本类的端口绑定方法 ——
        // 那样绑定与闭环门面拿到的是同一个实例。
        // 这里不再重复登记，避免「两份实例各写各的」。
        return capabilityRegistry;
    }

    /**
     * 构造能力注册表 —— <b>不接入端口解析</b>的便捷路径。
     *
     * <p><b>保留这个入口的理由</b>：
     * 守护测试（如各装配路径的一致性比对）需要<b>直接</b>拿到注册表，
     * 而不是通过 Spring 容器 —— 它们要对比的是「三条路径装出来的东西一样吗」，
     * 让容器参与只会引入与对比无关的变量。
     *
     * <p><b>与 {@code @Bean} 方法的关系</b>：
     * 本方法<b>不是</b> Bean 工厂 —— 它是那个工厂在「没有端口注册表」时的等价物。
     * 两者注册的能力集合必须一致，否则一致性守护会误报。
     *
     * @param tenantResolver 租户解析器
     * @return 能力注册表
     */
    public DefaultCapabilityRegistry capabilityRegistryWithoutPorts(
            TenantResolver tenantResolver) {
        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        DefaultCapabilityWiring.registerInto(
                registry,
                new DefaultCapabilityWiringOptions(
                        DefaultCapabilityWiring.DEFAULT_SKILLS_ROOT,
                        DefaultCapabilityWiring.DEFAULT_MEMORY_OWNER_KEY,
                        tenantResolver,
                        DefaultCapabilityWiring::selectSandboxBackend));
        return registry;
    }

    /**
     * 装配门面 —— 业务工程按定义装配出可运行智能体的单一入口。
     *
     * @param registry 能力注册表
     * @param clock    时钟
     * @return 装配门面
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentAssembler agentAssembler(DefaultCapabilityRegistry registry, Clock clock) {
        return AgentAssembler.create(registry, clock);
    }

    /**
     * 会话管理器 —— 会话生命周期、事件记录与并发控制。
     *
     * @param sessionStore   会话存储
     * @param eventStore     事件存储
     * @param eventStream    事件流
     * @param tenantResolver 租户解析器
     * @param properties     配置属性
     * @param clock          时钟
     * @param auditRecorder  治理面审计出口 —— 运行期动作经此进入审计中心
     * @return 会话管理器
     */
    @Bean
    @ConditionalOnMissingBean
    public SessionManager sessionManager(
            io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore sessionStore,
            SessionEventStore eventStore,
            SessionEventStream eventStream,
            TenantResolver tenantResolver,
            AgentPlatformProperties properties,
            Clock clock,
            GovernanceAuditRecorder auditRecorder) {
        return new SessionManager(
                sessionStore, eventStore, eventStream,
                () -> UUID.randomUUID().toString(),
                tenantResolver, clock, properties.turnWaitMillisOrDefault(),
                auditRecorder);
    }

    /**
     * 运行时装配入口。
     *
     * <p>业务方通过它按智能体名称与版本装配并调用智能体。
     *
     * @param assembler       装配门面
     * @param versionStore    版本存储
     * @param invoker         调用端口
     * @param tenantResolver  租户解析器
     * @param currentVersions 「当前生效版本」指针 —— 与注册中心共享同一份事实
     * @param auditRecorder   治理面审计出口 —— 运行成败经此进入审计中心
     * @return 运行时装配入口
     */
    @Bean
    @ConditionalOnMissingBean
    public AgentRuntime agentRuntime(
            AgentAssembler assembler,
            AgentVersionStore versionStore,
            AgentInvoker invoker,
            TenantResolver tenantResolver,
            CurrentVersionPointer currentVersions,
            GovernanceAuditRecorder auditRecorder) {
        return new AgentRuntime(
                assembler, versionStore, invoker, tenantResolver, currentVersions, auditRecorder);
    }

    /**
     * 运行期句柄缓存的失效出口 —— 治理面在版本指针变更后经此丢弃旧句柄。
     *
     * <p><b>为什么嵌入式路径也要暴露</b>：治理面（注册中心服务）可能由业务方
     * 自行装配并注入本端口。若嵌入式路径不提供这个端口，
     * 业务方的注册中心只能拿到「无操作」实现 ——
     * 版本指针变了而运行期仍命中旧句柄，
     * 也就是「修复代码存在但生产装配没接上」型缺陷。
     *
     * <p><b>为什么返回同一个实例</b>：本 Bean 返回的正是
     * {@code agentRuntime} Bean 本身（以端口类型暴露），
     * 因此容器里只有一个运行期对象，
     * 失效通知必然打在真正持有缓存的那个实例上。
     *
     * <p><b>为什么标 {@code @Primary}</b>：{@link AgentRuntime} 自身实现了
     * {@link AgentHandleCache}，以具体类型注册的 {@code agentRuntime} Bean
     * <b>也</b>匹配该端口类型 —— 不标首选就会变成
     * {@code NoUniqueBeanDefinitionException}。
     *
     * <p><b>为什么 Bean 名带 {@code agentPlatform} 前缀</b>：
     * 服务端形态下，{@code PlatformServerConfiguration} 也暴露一个同名端口 Bean。
     * 两者 Bean 名若相同，容器会按「后注册覆盖先注册」处理，
     * 而覆盖时保留的是<b>先注册者的类型信息</b> ——
     * 会出现「Bean 名是 agentHandleCache，实际类型却是 AgentRuntime」的类型错配。
     * 用<b>不同的 Bean 名</b>让两者共存，靠 {@code @ConditionalOnMissingBean}
     * 决定谁生效，靠 {@code @Primary} 决定注入时选谁。
     *
     * @param agentRuntime 运行时装配入口
     * @return 句柄缓存失效出口
     */
    @Bean("agentPlatformHandleCache")
    @ConditionalOnMissingBean(AgentHandleCache.class)
    @Primary
    public AgentHandleCache agentPlatformHandleCache(AgentRuntime agentRuntime) {
        return agentRuntime;
    }
}
