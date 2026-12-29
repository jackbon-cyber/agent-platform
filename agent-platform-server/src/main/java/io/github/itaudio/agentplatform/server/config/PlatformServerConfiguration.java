package io.github.itaudio.agentplatform.server.config;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiring;
import io.github.itaudio.agentplatform.core.capability.DefaultCapabilityWiringOptions;
import io.github.itaudio.agentplatform.core.capability.port.CapabilitySideTargets;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.RuleEvalJudgeAdapter;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.execution.postgres.PgApprovalStore;
import io.github.itaudio.agentplatform.adapter.governance.jdbc.JdbcAuditEventStore;
import io.github.itaudio.agentplatform.adapter.governance.jdbc.JdbcCredentialStore;
import io.github.itaudio.agentplatform.adapter.memory.pgvector.PgVectorLongTermStore;
import io.github.itaudio.agentplatform.server.service.EvalRunService;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalJudgePort;
import io.github.itaudio.agentplatform.core.port.DefaultPortRegistry;
import io.github.itaudio.agentplatform.core.port.PortResolver;
import io.github.itaudio.agentplatform.runtime.recovery.RecoveryScanScheduler;
import io.github.itaudio.agentplatform.server.service.AlwaysOnMainChainService;
import io.github.itaudio.agentplatform.server.service.ApprovalService;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.execution.ExecutionUnitPort;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventStore;
import io.github.itaudio.agentplatform.spi.inbound.TurnLeaseStore;
import io.github.itaudio.agentplatform.spi.inbound.UserDeliveryStore;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallKind;
import io.github.itaudio.agentplatform.spi.execution.recovery.StaleCallScanner;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.guardrails.store.ApprovalStore;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.starter.port.PortAssemblyProperties;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.runtime.session.SessionEventStream;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.server.crypto.AesGcmCredentialCipher;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentSessionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCredentialStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer;
import io.github.itaudio.agentplatform.runtime.store.InMemorySessionEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.CredentialCipher;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentSessionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import io.github.itaudio.agentplatform.spi.governance.store.CredentialStore;
import io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * 平台服务的 Bean 装配。
 *
 * <p><b>存储实现可替换</b>：各存储 SPI 的 Bean 都以接口类型暴露 ——
 * 换成数据库实现只需替换对应 Bean，本类的服务装配<b>一行不改</b>。
 *
 * <p><b>租户解析器可替换</b>：{@link TenantResolver} Bean 是唯一的租户来源；
 * 切到多租户时换掉它，业务代码不动。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({PlatformServerProperties.class, AlwaysOnStorageProperties.class,
        GovernancePersistenceProperties.class})
@Import({AlwaysOnStorageConfiguration.class, AlwaysOnP1Configuration.class})
public class PlatformServerConfiguration {

    /**
     * 时钟。
     *
     * @return UTC 时钟
     */
    @Bean
    public Clock platformClock() {
        return Clock.systemUTC();
    }

    /**
     * 租户解析器 —— 单租户默认实现。
     *
     * @param properties 配置属性
     * @return 租户解析器
     */
    @Bean
    public TenantResolver platformTenantResolver(PlatformServerProperties properties) {
        return new DefaultTenantResolver(properties.tenantIdOrDefault());
    }

    /**
     * 租户过滤守卫。
     *
     * @param tenantResolver 租户解析器
     * @return 租户过滤守卫
     */
    @Bean
    public TenantFilter platformTenantFilter(TenantResolver tenantResolver) {
        return new TenantFilter(tenantResolver);
    }

    /**
     * 智能体定义存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 定义存储
     */
    @Bean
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
    public AgentShareStore agentShareStore(TenantFilter tenantFilter) {
        return new InMemoryAgentShareStore(tenantFilter);
    }

    /**
     * 会话存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 会话存储
     */
    @Bean
    public AgentSessionStore agentSessionStore(TenantFilter tenantFilter) {
        return new InMemoryAgentSessionStore(tenantFilter);
    }

    /**
     * 会话事件存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 事件存储
     */
    @Bean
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
    public AuditEventStore auditEventStore(GovernancePersistenceProperties properties,
            TenantFilter tenantFilter, TenantResolver tenantResolver) {
        if (properties.jdbcConfigured()) {
            return new JdbcAuditEventStore(provider(properties), tenantResolver);
        }
        return new InMemoryAuditEventStore(tenantFilter);
    }

    /**
     * 「当前生效版本」指针存储 —— 注册中心与运行时装配入口共享同一份事实。
     *
     * <p>共享的意义：回滚到 1.0.0 之后，
     * 注册中心与运行时装配入口给出的「当前生效版本」答案<b>一致</b>。
     *
     * @param tenantFilter 租户过滤守卫
     * @return 指针存储
     */
    @Bean
    public CurrentVersionPointer currentVersionPointer(TenantFilter tenantFilter) {
        return new InMemoryCurrentVersionPointer(tenantFilter);
    }

    /**
     * 凭据加解密器 —— AES/GCM，密钥来自配置。
     *
     * <p><b>配置了密钥就用配置的</b>；未配置则生成随机密钥 ——
     * 随机密钥意味着进程重启后旧密文不可解，这在本地开发中可接受，
     * 但生产部署<b>必须</b>显式配置固定密钥。
     *
     * @param properties 配置属性
     * @return 加解密器
     */
    @Bean
    public CredentialCipher credentialCipher(PlatformServerProperties properties) {
        String keyId = properties.credentialKeyIdOrDefault();
        String encoded = properties.credentialKey();
        if (encoded == null || encoded.isBlank()) {
            return new AesGcmCredentialCipher(keyId, AesGcmCredentialCipher.generateKey());
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("凭据加密密钥不是合法的 Base64: " + exception.getMessage());
        }
        return new AesGcmCredentialCipher(keyId, keyBytes);
    }

    /**
     * 凭据存储。
     *
     * @param tenantFilter 租户过滤守卫
     * @param cipher       加解密器
     * @return 凭据存储
     */
    @Bean
    public CredentialStore credentialStore(GovernancePersistenceProperties properties,
            TenantFilter tenantFilter, TenantResolver tenantResolver, CredentialCipher cipher) {
        if (properties.jdbcConfigured()) {
            return new JdbcCredentialStore(provider(properties), tenantResolver, cipher);
        }
        return new InMemoryCredentialStore(tenantFilter, cipher);
    }

    /**
     * 审计中心服务。
     *
     * @param auditEventStore 审计事件存储
     * @param tenantFilter    租户过滤守卫
     * @param clock           时钟
     * @return 审计服务
     */
    @Bean
    public AuditService auditService(
            AuditEventStore auditEventStore, TenantFilter tenantFilter, Clock clock) {
        return new AuditService(auditEventStore, tenantFilter, clock);
    }

    /**
     * 智能体注册中心服务。
     *
     * <p><b>为什么要接上句柄缓存失效出口</b>：治理面是<b>唯一</b>的发布入口。
     * 若这里不把运行期的句柄缓存接上，发布 / 回滚 / 归档之后
     * 运行期仍可能命中<b>旧的</b>装配句柄 ——
     * 回滚到曾缓存过的版本时，跑的仍是旧配置。
     * 这正是「无人调用」型缺陷：修复代码存在，但生产装配没接上，等于没修。
     *
     * <p><b>为什么用 {@link ObjectProvider}</b>：{@link AgentRuntime}
     * 同时是本类里 {@code agentRuntime} Bean 的产出方，
     * 而 {@code agentRegistryService} 又需要它作为失效出口 ——
     * 直接按类型注入会形成<b>循环依赖</b>。
     * 用 {@link ObjectProvider} 延迟到 Bean 实际创建时再取，
     * 既打破循环，又保证装配顺序无关。
     *
     * @param definitionStore 定义存储
     * @param versionStore    版本存储
     * @param shareStore      共享关系存储
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     * @param currentVersions 「当前生效版本」指针
     * @param handleCache     运行期句柄缓存失效出口
     * @return 注册中心服务
     */
    @Bean
    public AgentRegistryService agentRegistryService(
            AgentDefinitionStore definitionStore,
            AgentVersionStore versionStore,
            AgentShareStore shareStore,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock,
            CurrentVersionPointer currentVersions,
            ObjectProvider<AgentHandleCache> handleCache) {
        return new AgentRegistryService(
                definitionStore, versionStore, shareStore, tenantFilter, auditService, clock,
                currentVersions, handleCache.getIfAvailable(() -> AgentHandleCache.NoOp.INSTANCE));
    }

    /**
     * 审批存储 —— 内存态。
     *
     * <p><b>租户按当前上下文解析</b>：与数据库实现同口径。
     * 若在这里把租户定死，多租户切换后两者行为就会分叉，
     * 而契约测试跑的是同一组断言，分叉只会在生产里暴露。
     *
     * @param tenantResolver 租户解析器
     * @return 审批存储
     */
    @Bean
    @ConditionalOnMissingBean(ApprovalStore.class)
    public ApprovalStore approvalStore(GovernancePersistenceProperties properties,
            TenantResolver tenantResolver) {
        if (properties.jdbcConfigured()) {
            return new PgApprovalStore(provider(properties), tenantResolver);
        }
        return new InMemoryApprovalStore(tenantResolver::currentTenant);
    }

    /**
     * 审批服务 —— 人机协同的人工介入入口。
     *
     * @param approvalStore 审批存储
     * @param auditService  审计服务
     * @param clock         时钟
     * @return 审批服务
     */
    @Bean
    public ApprovalService approvalService(
            ApprovalStore approvalStore, AuditService auditService, Clock clock) {
        return new ApprovalService(approvalStore, auditService, clock);
    }

    /**
     * 常驻 Agent P0 主链路 —— 复用执行单元、审批与内存存储端口。
     *
     * @param tenantResolver 租户解析器
     * @param executionUnit  执行单元端口
     * @param approvalService 审批服务
     * @param clock          时钟
     * @return 主链路编排服务
     */
    @Bean
    @ConditionalOnMissingBean(AlwaysOnMainChainService.class)
    public AlwaysOnMainChainService alwaysOnMainChainService(
            InboundEventStore inboundEventStore,
            TurnLeaseStore turnLeaseStore,
            UserDeliveryStore userDeliveryStore,
            ExecutionUnitPort executionUnit,
            ApprovalService approvalService,
            Clock clock) {
        return new AlwaysOnMainChainService(
                inboundEventStore,
                turnLeaseStore,
                userDeliveryStore,
                executionUnit,
                approvalService,
                clock);
    }

    /**
     * 执行单元端口 —— 平台服务里执行事实的入口。
     *
     * <p><b>为什么需要这个 Bean</b>：
     * 执行单元的实现、幂等边界、恢复扫描器都已存在，但<b>没有任何运行中的路径实例化它们</b>。
     * 组件齐全而不接线，等于能力为零 —— 这类缺陷在单元测试里全绿，
     * 因为单元测试自己 {@code new} 出了对象。
     *
     * <p><b>选择来自端口解析</b>：部署配置选中哪个实现（PostgreSQL 或内存态）
     * 由 {@code execution.unit} 端口决定，与其余端口同一口径。
     * 未接入端口注册表时退回内存态 —— 它 {@code degraded()} 如实返回 {@code true}，
     * 降级不会被静默掩盖。
     *
     * @param portRegistry 端口注册表；未提供表示不接入端口解析
     * @param portProperties 端口装配配置；未提供表示无部署侧显式配置
     * @param tenantResolver 租户解析器
     * @param clock 时钟
     * @return 执行单元端口
     */
    @Bean
    @ConditionalOnMissingBean(ExecutionUnitPort.class)
    public ExecutionUnitPort executionUnit(
            ObjectProvider<PortRegistry> portRegistry,
            ObjectProvider<PortAssemblyProperties> portProperties,
            TenantResolver tenantResolver,
            Clock clock) {
        PortRegistry registry = portRegistry.getIfAvailable();
        if (registry != null) {
            PortAssemblyProperties properties = portProperties.getIfAvailable();
            Map<String, String> explicitConfig =
                    properties == null ? Map.of() : properties.explicitImplementations();
            try {
                PortResolution resolution =
                        new PortResolver(registry).resolve(EXECUTION_UNIT_PORT_ID, List.of(), explicitConfig);
                Object instance = ((DefaultPortRegistry) registry)
                        .supplyInstance(resolution.implementationId());
                if (instance instanceof ExecutionUnitPort unit) {
                    return unit;
                }
            } catch (RuntimeException unavailable) {
                // 端口实现不可用：退回内存态并保持降级可见，而不是让服务起不来。
                // 执行事实的写入失败才是致命的，装配失败可以先降级。
            }
        }
        return new InMemoryExecutionUnitAdapter(
                new InMemoryExecutionStore(tenantResolver.currentTenant()));
    }

    /**
     * 恢复扫描调度器 —— 让超期与未知的调用真的会被发现。
     *
     * <p><b>默认不创建</b>：只有显式开启时才产出 Bean。
     * 后台线程是部署方的选择，不是引入依赖的副作用。
     *
     * <p><b>它不重放</b>：扫描结果只被登记为待处理事实
     * （{@code NEEDS_PROBE} / {@code NEEDS_HUMAN}），
     * 是否重放取决于查证结论与人的判断 ——
     * 把重放藏进后台循环，等于让「可能重复扣费」的决定发生在没人看着的地方。
     *
     * @param executionUnit   执行单元（提供执行事实）
     * @param properties      配置属性
     * @param clock           时钟
     * @param auditService    审计服务
     * @return 调度器；未启用时为 {@code null}（不注册 Bean）
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(RecoveryScanScheduler.class)
    public RecoveryScanScheduler recoveryScanScheduler(
            ObjectProvider<ExecutionUnitPort> executionUnit,
            PlatformServerProperties properties,
            Clock clock,
            AuditService auditService) {
        PlatformServerProperties.RecoveryScan scan = properties.recoveryScan();
        if (scan == null || !scan.enabledOrDefault()) {
            // 未启用：返回 null 让 Spring 不注册该 Bean，而不是注册一个不工作的空壳。
            return null;
        }
        ExecutionUnitPort unit = executionUnit.getIfAvailable();
        if (unit == null) {
            return null;
        }
        return new RecoveryScanScheduler(
                new StaleCallScanner(unit.store()),
                round -> recordRecoveryRound(round, auditService),
                clock,
                scan.limitOrDefault())
                .start(scan.intervalSecondsOrDefault());
    }

    /**
     * 把一轮扫描结果记入审计。
     *
     * <p><b>为什么要审计而不是只打日志</b>：
     * 「有调用卡住了、却没有人知道」是这类系统最典型的失败方式。
     * 扫描发现的东西必须进入有人看的地方。
     *
     * @param round        本轮结果
     * @param auditService 审计服务
     */
    private static void recordRecoveryRound(
            RecoveryScanScheduler.ScanRound round, AuditService auditService) {
        if (round.needingAttention() == 0) {
            return;
        }
        auditService.record(
                RECOVERY_SCAN_SUBJECT,
                AuditAction.RUN_FAILED,
                RECOVERY_SCAN_TARGET,
                AuditResult.FAILURE,
                "恢复扫描发现 " + round.needingAttention() + " 个调用需要过问（查证 "
                        + round.of(StaleCallKind.NEEDS_PROBE).size() + "，人工 "
                        + round.of(StaleCallKind.NEEDS_HUMAN).size() + "），扫描时刻 "
                        + round.scannedAt() + (round.truncated() ? "（已触上限，仍有积压）" : ""));
    }

    /** 恢复扫描的动作主体。 */
    private static final String RECOVERY_SCAN_SUBJECT = "recovery-scan";

    /** 恢复扫描的审计目标。 */
    private static final String RECOVERY_SCAN_TARGET = "execution.recovery";

    /** 执行单元端口标识 —— 与 {@link ExecutionUnitPort#PORT_ID} 同一口径。 */
    private static final String EXECUTION_UNIT_PORT_ID = ExecutionUnitPort.PORT_ID;

    /**
     * 凭据托管服务。
     *
     * @param credentialStore 凭据存储
     * @param cipher          加解密器
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     * @return 凭据服务
     */
    @Bean
    public CredentialService credentialService(
            CredentialStore credentialStore,
            CredentialCipher cipher,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock) {
        return new CredentialService(
                credentialStore, cipher, tenantFilter, auditService, clock);
    }

    /**
     * 能力注册表 —— 由 adapter 的框架构建器供给构建器。
     *
     * <p><b>默认能力已注册</b>：本 Bean 走
     * {@link DefaultCapabilityWiring} 注册平台已实现的能力 ——
     * 否则「声明了能力」与「装得上能力」之间缺一环，
     * 脚手架生成的工程会在装配期报「能力未注册」。
     *
     * <p><b>注册 ≠ 启用</b>：注册表里有全部能力，
     * 但装配时仍然只装配定义<b>显式声明过</b>的那几项。
     *
     * <p><b>接入端口注册表与部署配置</b>：
     * 端口注册表提供「有哪些端口实现可选」，
     * 部署配置提供「这个端口用哪个实现」——
     * 二者一起才让「后端选择来自部署配置」在 server 路径上同样成立。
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
        CapabilitySideTargets capabilitySideTargets = new CapabilitySideTargets();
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
     * 装配门面。
     *
     * @param registry 能力注册表
     * @param clock    时钟
     * @return 装配门面
     */
    @Bean
    public AgentAssembler agentAssembler(DefaultCapabilityRegistry registry, Clock clock) {
        return AgentAssembler.create(registry, clock);
    }

    /**
     * 注册中心客户端 —— 供 Maven Plugin 等外部调用方使用。
     *
     * <p>本实现是<b>进程内</b>的；平台以服务形态部署时，
     * 可另提供一个基于 HTTP 的实现，<b>调用方代码不改</b>。
     *
     * @param registryService 注册中心服务
     * @return 注册中心客户端
     */
    @Bean
    public io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient agentRegistryClient(
            AgentRegistryService registryService) {
        return new io.github.itaudio.agentplatform.server.service.LocalAgentRegistryClient(
                registryService);
    }

    /**
     * 会话事件流。
     *
     * @param properties 配置属性（回放条数）
     * @return 事件流
     */
    @Bean
    public SessionEventStream sessionEventStream(PlatformServerProperties properties) {
        return new SessionEventStream(properties.eventReplayLimitOrDefault());
    }

    /**
     * 会话管理器 —— 会话生命周期、事件记录与并发控制。
     *
     * @param sessionStore  会话存储
     * @param eventStore    事件存储
     * @param eventStream   事件流
     * @param tenantResolver 租户解析器
     * @param properties    配置属性
     * @param clock         时钟
     * @param auditService  审计服务 —— 运行期动作经此进入审计中心
     * @return 会话管理器
     */
    @Bean
    public SessionManager sessionManager(
            AgentSessionStore sessionStore,
            SessionEventStore eventStore,
            SessionEventStream eventStream,
            TenantResolver tenantResolver,
            PlatformServerProperties properties,
            Clock clock,
            AuditService auditService) {
        return new SessionManager(
                sessionStore, eventStore, eventStream,
                () -> UUID.randomUUID().toString(),
                tenantResolver, clock, properties.turnWaitMillisOrDefault(),
                auditService);
    }

    /**
     * 调用端口的默认实现 —— <b>真实驱动框架智能体执行</b>。
     *
     * <p><b>为什么不再是「明确失败」的占位</b>：先前的默认实现
     * {@code UnboundAgentInvoker} 必然失败 —— 平台装配出的智能体从未真正执行过。
     * 默认实现应当是「能用的那个」。
     *
     * <p><b>框架类型不出本配置类</b>：真实实现位于 adapter
     * （框架类型的唯一合法出口），本类只引用其平台侧类型。
     *
     * <p><b>业务方仍可覆盖</b>：本 Bean 未标 {@code @ConditionalOnMissingBean}
     * 是<b>刻意</b>的 —— server 是平台自身的部署形态，
     * 业务方自定义 {@link AgentInvoker} 的场景走 Starter（嵌入式路径）。
     *
     * @return 调用端口
     */
    @Bean
    public AgentInvoker agentInvoker() {
        return new io.github.itaudio.agentplatform.adapter.FrameworkAgentInvoker();
    }

    /**
     * 运行时装配入口 —— 业务工程通过 Starter 获得的核心入口。
     *
     * @param assembler       装配门面
     * @param versionStore    版本存储
     * @param invoker         调用端口
     * @param tenantResolver  租户解析器
     * @param currentVersions 「当前生效版本」指针 —— 与注册中心共享同一份事实
     * @param auditService    审计服务 —— 运行成败经此进入审计中心
     * @return 运行时装配入口
     */
    @Bean
    public AgentRuntime agentRuntime(
            AgentAssembler assembler,
            AgentVersionStore versionStore,
            AgentInvoker invoker,
            TenantResolver tenantResolver,
            CurrentVersionPointer currentVersions,
            AuditService auditService) {
        return new AgentRuntime(
                assembler, versionStore, invoker, tenantResolver, currentVersions, auditService);
    }

    /**
     * 运行期句柄缓存的失效出口 —— 治理面在版本指针变更后经此丢弃旧句柄。
     *
     * <p><b>为什么单独暴露一个 Bean</b>：{@link AgentRuntime} 同时承担
     * 「运行时装配入口」与「句柄缓存持有者」两个角色。
     * 治理面（{@link AgentRegistryService}）只应知道<b>失效端口</b>，
     * 不该反向依赖运行期的具体实现 ——
     * 依赖方向保持 {@code server → spi ← runtime}。
     *
     * <p><b>为什么标 {@code @Primary}</b>：{@link AgentRuntime} 自身实现了
     * {@link AgentHandleCache}，因此以具体类型注册的 {@code agentRuntime} Bean
     * <b>也</b>匹配该端口类型 —— 容器里会出现两个候选，
     * 按类型注入就变成 {@code NoUniqueBeanDefinitionException}。
     * 标 {@code @Primary} 把端口类型的<b>首选</b>候选明确指向本 Bean，
     * 消解歧义。
     *
     * <p><b>为什么 Bean 名带 {@code server} 标识</b>：
     * Starter 的自动配置也暴露一个端口 Bean（嵌入式路径）。
     * 两者 Bean 名若相同，容器按「后注册覆盖先注册」处理时
     * 保留的是<b>先注册者的类型信息</b> ——
     * 会出现「Bean 名是 X，实际类型却是 AgentRuntime」的类型错配。
     * 用<b>不同的 Bean 名</b>让两者共存，
     * 靠 {@code @ConditionalOnMissingBean} 决定谁生效。
     *
     * <p><b>为什么不会产生「两份缓存」</b>：本 Bean 返回的正是同一个
     * {@link AgentRuntime} 实例（以端口类型暴露），
     * 因此容器里只有一个运行期对象，
     * 不存在失效通知打不到真正缓存上的问题。
     *
     * @param agentRuntime 运行时装配入口
     * @return 句柄缓存失效出口
     */
    @Bean("serverAgentHandleCache")
    @ConditionalOnMissingBean(AgentHandleCache.class)
    @Primary
    public AgentHandleCache agentHandleCache(AgentRuntime agentRuntime) {
        return agentRuntime;
    }

    /**
     * 评估数据集端口 —— 默认装配本地实现（能力声明如实标注降级）。
     *
     * <p>为什么默认装配而非可选：评估入口若依赖可选 Bean，
     * 生产路径永远没有评估;降级实现本就是为「无外部依赖也能跑」设计的。
     *
     * @return 数据集端口
     */
    @Bean
    @ConditionalOnMissingBean(EvalDatasetPort.class)
    public EvalDatasetPort evalDatasetPort() {
        return new LocalEvalDatasetAdapter();
    }

    /**
     * 评估判定器端口 —— 默认装配规则判定器（能力声明如实标注降级）。
     *
     * @return 判定器端口
     */
    @Bean
    @ConditionalOnMissingBean(EvalJudgePort.class)
    public EvalJudgePort evalJudgePort() {
        return new RuleEvalJudgeAdapter();
    }

    /**
     * 评估运行时服务 —— 经真实 {@link AgentRuntime} 逐条产出后打分。
     *
     * @param datasetPort 数据集端口
     * @param judgePort   判定器端口
     * @param agentRuntime 运行时装配入口
     * @return 评估服务
     */
    @Bean
    public EvalRunService evalRunService(EvalDatasetPort datasetPort, EvalJudgePort judgePort,
            AgentRuntime agentRuntime) {
        return new EvalRunService(datasetPort, judgePort,
                (agentName, version, sessionId, input) -> {
                    AgentInvoker.InvocationResult result =
                            agentRuntime.invoke(agentName, version, sessionId, input);
                    if (result == null || !result.success()) {
                        throw new IllegalStateException(result == null
                                ? "智能体调用无结果: " + agentName
                                : "智能体调用失败: " + result.error());
                    }
                    return result.output();
                });
    }

    /**
     * 构造治理存储 JDBC 连接工厂。
     *
     * @param properties 治理持久化配置
     * @return 连接工厂
     */
    private static PgVectorLongTermStore.ConnectionProvider provider(
            GovernancePersistenceProperties properties) {
        return () -> {
            try {
                return DriverManager.getConnection(
                        properties.jdbcUrl(), properties.username(), properties.password());
            } catch (SQLException exception) {
                throw new IllegalStateException("获取治理存储数据库连接失败", exception);
            }
        };
    }
}
