package io.github.itaudio.agentplatform.server.service;

import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentDefinition;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 智能体注册中心服务 —— 版本登记、发布、回滚、归档与共享授权。
 *
 * <p><b>「当前生效版本」存在哪里</b>：存在定义实体之外的一层
 * {@code currentVersion} 指针，由本服务经 {@link CurrentVersionPointer} 持有。
 * 之所以不放在 {@link AgentVersion} 实体里：
 * 「哪个版本当前生效」是<b>智能体级别</b>的状态，而不是版本自身的属性 ——
 * 放在版本实体里，回滚就变成了「改所有版本的字段」。
 *
 * <p><b>指针按租户隔离</b>：指针表的键是 {@code (tenantId, agentName)} 复合键，
 * 与存储实现的复合键同构。
 * 若指针只按智能体名分键，两个租户持有同名智能体时，
 * 一方的发布或归档会<b>清掉另一方</b>的生效版本指针 ——
 * 跨租户只影响<b>指针</b>，不删除任何数据。
 * 指针是<b>服务内部</b>的状态，<b>不进入存储 SPI</b> ——
 * 存储 SPI 的方法签名仍然零租户参数，租户过滤依旧由存储层强制注入。
 *
 * <p><b>指针是共享契约</b>：运行时装配入口（runtime 模块）读的是<b>同一个</b>指针，
 * 因此「注册中心认为生效的版本」与「运行时装配的版本」永远一致 ——
 * 回滚到 1.0.0 之后，两边都答 1.0.0。
 *
 * <p><b>回滚的语义</b>：只改指针，<b>不动任何版本实体</b> ——
 * 因此回滚后旧版本仍可查，被回滚掉的那个版本也仍在注册表中。
 *
 * <p><b>可见范围</b>：智能体对某主体可见，当且仅当
 * 该主体是所有者，<b>或</b>该主体被显式共享了访问权。
 * 共享关系一经建立即被记录。
 */
public final class AgentRegistryService {

    /** 定义存储。 */
    private final AgentDefinitionStore definitionStore;

    /** 版本存储。 */
    private final AgentVersionStore versionStore;

    /** 共享关系存储。 */
    private final AgentShareStore shareStore;

    /** 租户过滤守卫。 */
    private final TenantFilter tenantFilter;

    /** 审计服务。 */
    private final AuditService auditService;

    /** 时钟。 */
    private final Clock clock;

    /** 「当前生效版本」指针 —— 按租户隔离的复合键。 */
    private final CurrentVersionPointer currentVersions;

    /** 句柄缓存失效出口 —— 版本指针变更后丢弃运行期缓存的旧句柄。 */
    private final AgentHandleCache handleCache;

    /**
     * 构造注册中心服务 —— 自带进程内指针存储。
     *
     * <p>本重载为<b>便捷入口</b>：它自建一个 {@link CurrentVersionPointer} 实现，
     * 指针与本服务同生命周期。
     * 需要与其他组件<b>共享</b>同一个指针（如运行时装配入口）时，
     * 请用接收 {@link CurrentVersionPointer} 的重载。
     *
     * @param definitionStore 定义存储
     * @param versionStore    版本存储
     * @param shareStore      共享关系存储
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     */
    public AgentRegistryService(
            AgentDefinitionStore definitionStore,
            AgentVersionStore versionStore,
            AgentShareStore shareStore,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock) {
        this(definitionStore, versionStore, shareStore, tenantFilter, auditService, clock,
                new io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer(
                        tenantFilter));
    }

    /**
     * 构造注册中心服务。
     *
     * @param definitionStore 定义存储
     * @param versionStore    版本存储
     * @param shareStore      共享关系存储
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     * @param currentVersions 「当前生效版本」指针；不可为 {@code null}
     */
    public AgentRegistryService(
            AgentDefinitionStore definitionStore,
            AgentVersionStore versionStore,
            AgentShareStore shareStore,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock,
            CurrentVersionPointer currentVersions) {
        this(definitionStore, versionStore, shareStore, tenantFilter, auditService, clock,
                currentVersions, AgentHandleCache.NoOp.INSTANCE);
    }

    /**
     * 构造治理面服务 —— 带句柄缓存失效出口。
     *
     * <p><b>为什么需要这个出口</b>：运行期把装配好的句柄按「名称@版本」缓存。
     * 一旦<b>生效版本指针</b>变了（发布 / 回滚 / 归档），
     * 缓存里的旧句柄就不再对应当前生效的定义 ——
     * 回滚到 1.0.0 后运行时仍跑 1.1.0 的配置，就是这类失配的典型症状。
     * 治理面是<b>唯一</b>的版本变更入口，因此失效通知必须由这里发出。
     *
     * @param definitionStore 定义存储
     * @param versionStore    版本存储
     * @param shareStore      共享关系存储
     * @param tenantFilter    租户过滤守卫
     * @param auditService    审计服务
     * @param clock           时钟
     * @param currentVersions 「当前生效版本」指针；不可为 {@code null}
     * @param handleCache     句柄缓存失效出口；不可为 {@code null}
     */
    public AgentRegistryService(
            AgentDefinitionStore definitionStore,
            AgentVersionStore versionStore,
            AgentShareStore shareStore,
            TenantFilter tenantFilter,
            AuditService auditService,
            Clock clock,
            CurrentVersionPointer currentVersions,
            AgentHandleCache handleCache) {
        this.definitionStore = definitionStore;
        this.versionStore = versionStore;
        this.shareStore = shareStore;
        this.tenantFilter = tenantFilter;
        this.auditService = auditService;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.currentVersions = currentVersions;
        this.handleCache = handleCache == null ? AgentHandleCache.NoOp.INSTANCE : handleCache;
    }

    /**
     * 发布一个新版本。
     *
     * <p><b>同名称多版本共存</b>：发布新版本不会覆盖旧版本 ——
     * 旧版本始终可查。发布后该版本成为<b>当前生效版本</b>。
     *
     * @param agentName 智能体名称
     * @param version   版本号
     * @param specYaml  智能体定义原文
     * @param owner     所有者主体标识
     * @param actor     发布者主体标识
     * @return 发布后的版本实体
     * @throws IllegalArgumentException 参数缺失时抛出
     */
    public AgentVersion publish(
            String agentName, String version, String specYaml, String owner, String actor) {
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        if (specYaml == null || specYaml.isBlank()) {
            throw new IllegalArgumentException("智能体定义原文不能为空");
        }
        if (owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("所有者主体标识不能为空");
        }
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("发布者主体标识不能为空");
        }
        Instant now = Instant.now(clock);
        String tenantId = tenantFilter.currentTenant();

        // 身份：不存在则登记，存在则保留原所有者（所有者不因发布而改变）。
        if (definitionStore.findByName(agentName).isEmpty()) {
            definitionStore.save(new AgentDefinition(tenantId, agentName, owner, now));
        }

        AgentVersion published = new AgentVersion(
                tenantId, agentName, version, specYaml, actor, now, false);
        versionStore.save(published);
        currentVersions.set(agentName, version);

        auditService.record(actor, AuditAction.AGENT_PUBLISHED, agentName + "@" + version,
                AuditResult.SUCCESS, "发布智能体版本 " + version);
        auditService.record(actor, AuditAction.DEFINITION_CHANGED, agentName,
                AuditResult.SUCCESS, "智能体定义发生变更，版本 " + version);
        // 生效指针已变 —— 运行期缓存的旧句柄不再对应当前生效的定义，必须丢弃。
        handleCache.evict(agentName);
        return published;
    }

    /**
     * 回滚到历史版本。
     *
     * <p><b>当前生效版本变更，旧版本仍可查</b>：
     * 只改指针，不动版本实体。
     *
     * @param agentName 智能体名称
     * @param version   目标版本号
     * @param actor     操作主体标识
     * @return 回滚后当前生效的版本实体
     * @throws IllegalStateException 目标版本不存在时抛出
     */
    public AgentVersion rollback(String agentName, String version, String actor) {
        AgentVersion target = versionStore.find(agentName, version)
                .orElseThrow(() -> new IllegalStateException(
                        "回滚目标版本不存在: " + agentName + "@" + version));
        currentVersions.set(agentName, version);
        auditService.record(actor, AuditAction.AGENT_ROLLED_BACK, agentName + "@" + version,
                AuditResult.SUCCESS, "回滚到版本 " + version);
        // 回滚后生效的是另一个版本的定义 —— 运行期缓存必须丢弃，否则仍跑旧定义。
        handleCache.evict(agentName);
        return target;
    }

    /**
     * 归档一个版本。
     *
     * <p>归档后该版本不再出现在生效版本列表中，但<b>仍可查询</b>。
     *
     * @param agentName 智能体名称
     * @param version   目标版本号
     * @param actor     操作主体标识
     * @return 归档后的版本实体
     * @throws IllegalStateException 目标版本不存在时抛出
     */
    public AgentVersion archive(String agentName, String version, String actor) {
        AgentVersion target = versionStore.find(agentName, version)
                .orElseThrow(() -> new IllegalStateException(
                        "归档目标版本不存在: " + agentName + "@" + version));
        AgentVersion archived = target.archivedCopy();
        versionStore.save(archived);
        if (version.equals(currentVersions.get(agentName).orElse(null))) {
            // 当前生效版本被归档 —— 生效指针失效，调用方需显式指定版本。
            currentVersions.remove(agentName);
        }
        auditService.record(actor, AuditAction.AGENT_ARCHIVED, agentName + "@" + version,
                AuditResult.SUCCESS, "归档智能体版本 " + version);
        // 归档改变了该名称下的可用版本集合 —— 运行期缓存必须丢弃。
        handleCache.evict(agentName);
        return archived;
    }

    /**
     * 列出某名称下的全部版本（含已归档）。
     *
     * @param agentName 智能体名称
     * @return 版本列表
     */
    public List<AgentVersion> versions(String agentName) {
        return versionStore.listByAgent(agentName);
    }

    /**
     * 查询当前生效版本。
     *
     * @param agentName 智能体名称
     * @return 当前生效版本；无生效版本时为空
     */
    public Optional<AgentVersion> currentVersion(String agentName) {
        String version = currentVersions.get(agentName).orElse(null);
        if (version == null) {
            return Optional.empty();
        }
        return versionStore.find(agentName, version);
    }

    /**
     * 把智能体共享给指定主体。
     *
     * <p><b>共享关系被记录</b>：写入共享关系存储，并记审计。
     *
     * @param agentName 智能体名称
     * @param version   被共享的版本；空串表示共享全部版本
     * @param grantee   被授权主体标识
     * @param actor     授权者主体标识
     * @return 建立后的共享关系
     */
    public AgentShare share(String agentName, String version, String grantee, String actor) {
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (version == null) {
            throw new IllegalArgumentException("被共享的版本不能为 null");
        }
        if (grantee == null || grantee.isBlank()) {
            throw new IllegalArgumentException("被授权主体标识不能为空");
        }
        AgentShare share = new AgentShare(
                tenantFilter.currentTenant(), agentName, version, grantee, actor, Instant.now(clock));
        shareStore.save(share);
        auditService.record(actor, AuditAction.AGENT_SHARED, agentName,
                AuditResult.SUCCESS, "共享给主体 " + grantee);
        return share;
    }

    /**
     * 判断某主体是否可见某智能体。
     *
     * <p><b>可见的三条路径</b>：所有者、被共享该版本、被共享全部版本。
     *
     * @param agentName 智能体名称
     * @param version   版本号；为空时按当前生效版本判断
     * @param subject   主体标识
     * @return 可见时为 {@code true}
     */
    public boolean isVisibleTo(String agentName, String version, String subject) {
        if (agentName == null || agentName.isBlank() || subject == null || subject.isBlank()) {
            return false;
        }
        Optional<AgentDefinition> definition = definitionStore.findByName(agentName);
        if (definition.isPresent() && definition.get().owner().equals(subject)) {
            return true;
        }
        String resolvedVersion = version;
        if (resolvedVersion == null || resolvedVersion.isBlank()) {
            resolvedVersion = currentVersions.get(agentName).orElse(null);
        }
        for (AgentShare share : shareStore.listByAgent(agentName)) {
            if (!share.grantee().equals(subject)) {
                continue;
            }
            if (resolvedVersion == null || share.covers(resolvedVersion)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 列出某主体可见的全部智能体名称。
     *
     * @param subject 主体标识
     * @return 智能体名称列表
     */
    public List<String> visibleAgents(String subject) {
        java.util.List<String> result = new java.util.ArrayList<>();
        for (AgentDefinition definition : definitionStore.listAll()) {
            if (definition.owner().equals(subject) || isVisibleTo(definition.name(), null, subject)) {
                result.add(definition.name());
            }
        }
        return List.copyOf(result);
    }
}
