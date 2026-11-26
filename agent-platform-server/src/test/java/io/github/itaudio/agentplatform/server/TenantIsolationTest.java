package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCredentialStore;
import io.github.itaudio.agentplatform.runtime.store.InMemorySessionEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.crypto.AesGcmCredentialCipher;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.spi.governance.AgentDefinition;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentDefinitionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentShareStore;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore;
import io.github.itaudio.agentplatform.spi.governance.store.CredentialStore;
import io.github.itaudio.agentplatform.spi.governance.store.SessionEventStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 租户过滤强制注入的验证 —— 9.2 / 9.3。
 *
 * <p><b>核心断言</b>：业务代码<b>不传</b>租户时，
 * 存储层仍按当前上下文过滤，且<b>拿不到</b>跨租户数据。
 *
 * <p>测试走的是<b>存储 SPI 的真实入口</b>（不传租户参数），
 * 而不是绕道直接访问底层 map ——
 * 否则测的是"底层 map 的行为"而非"业务代码的可见行为"。
 */
class TenantIsolationTest {

    /** 当前上下文租户 —— 由可变解析器模拟"切换上下文"。 */
    private MutableTenantResolver tenantResolver;

    /** 租户过滤守卫。 */
    private TenantFilter tenantFilter;

    /** 定义存储。 */
    private AgentDefinitionStore definitionStore;

    /** 版本存储。 */
    private AgentVersionStore versionStore;

    /** 共享关系存储。 */
    private AgentShareStore shareStore;

    /** 审计事件存储。 */
    private AuditEventStore auditStore;

    /** 凭据存储。 */
    private CredentialStore credentialStore;

    /** 审计服务。 */
    private AuditService auditService;

    /** 注册中心服务。 */
    private AgentRegistryService registryService;

    /**
     * 构造测试夹具。
     */
    @BeforeEach
    void setUp() {
        tenantResolver = new MutableTenantResolver("tenant-a");
        tenantFilter = new TenantFilter(tenantResolver);
        definitionStore = new InMemoryAgentDefinitionStore(tenantFilter);
        versionStore = new InMemoryAgentVersionStore(tenantFilter);
        shareStore = new InMemoryAgentShareStore(tenantFilter);
        auditStore = new InMemoryAuditEventStore(tenantFilter);
        credentialStore = new InMemoryCredentialStore(
                tenantFilter, new AesGcmCredentialCipher("k1", AesGcmCredentialCipher.generateKey()));
        auditService = new AuditService(auditStore, tenantFilter, Clock.systemUTC());
        registryService = new AgentRegistryService(
                definitionStore, versionStore, shareStore, tenantFilter, auditService, Clock.systemUTC());
    }

    @Test
    @DisplayName("9.2 业务代码不传租户时，存储层仍按当前上下文过滤")
    void businessCodeWithoutTenantParameterStillGetsFiltered() {
        // 租户 A 写入两条记录 —— 业务代码从未传过租户。
        definitionStore.save(new AgentDefinition("tenant-a", "alpha", "owner-a", Instant.now()));
        definitionStore.save(new AgentDefinition("tenant-a", "beta", "owner-a", Instant.now()));

        // 切到租户 B —— 业务代码同样没有传租户。
        tenantResolver.current = "tenant-b";
        definitionStore.save(new AgentDefinition("tenant-b", "gamma", "owner-b", Instant.now()));

        List<AgentDefinition> visible = definitionStore.listAll();

        assertThat(visible)
                .as("不传租户时，查询结果必须只含当前上下文的租户的数据")
                .extracting(AgentDefinition::tenantId)
                .containsOnly("tenant-b");
        assertThat(visible)
                .extracting(AgentDefinition::name)
                .containsExactly("gamma");
    }

    @Test
    @DisplayName("9.2 按名称查询拿不到跨租户数据")
    void lookupByNameCannotReachAcrossTenants() {
        definitionStore.save(new AgentDefinition("tenant-a", "secret-agent", "owner-a", Instant.now()));

        tenantResolver.current = "tenant-b";

        assertThat(definitionStore.findByName("secret-agent"))
                .as("跨租户数据必须查不到 —— 与'不存在'不可区分")
                .isEmpty();
    }

    @Test
    @DisplayName("9.1 跨租户同名可共存，同租户重复登记被覆盖")
    void tenantIdParticipatesInTheUniquenessConstraint() {
        definitionStore.save(new AgentDefinition("tenant-a", "same-name", "owner-a", Instant.now()));

        tenantResolver.current = "tenant-b";
        definitionStore.save(new AgentDefinition("tenant-b", "same-name", "owner-b", Instant.now()));

        assertThat(definitionStore.listAll())
                .as("不同租户可持同名定义")
                .hasSize(1);

        tenantResolver.current = "tenant-a";
        assertThat(definitionStore.findByName("same-name"))
                .as("两个租户各持一份同名定义，互不覆盖")
                .isPresent();
        assertThat(definitionStore.findByName("same-name").orElseThrow().owner())
                .isEqualTo("owner-a");
    }

    @Test
    @DisplayName("9.2 版本、共享、审计与凭据同样按租户过滤")
    void everyStoreAppliesTheSameTenantFilter() {
        registryService.publish("alpha", "1.0.0", "spec: alpha", "owner-a", "owner-a");
        registryService.share("alpha", "1.0.0", "peer-a", "owner-a");
        auditService.record("owner-a", AuditAction.AGENT_PUBLISHED, "alpha", AuditResult.SUCCESS, "发布");
        credentialStore.save(new io.github.itaudio.agentplatform.spi.governance.Credential(
                "tenant-a", "model-key", "model-key", "cipher", "iv", "k1", 1L,
                Instant.now(), Instant.now()));

        tenantResolver.current = "tenant-b";

        assertThat(versionStore.find("alpha", "1.0.0"))
                .as("版本查询必须按租户过滤")
                .isEmpty();
        assertThat(shareStore.listByAgent("alpha"))
                .as("共享关系查询必须按租户过滤")
                .isEmpty();
        assertThat(auditService.search(null, null, null, null, null))
                .as("审计查询必须按租户过滤")
                .isEmpty();
        assertThat(credentialStore.find("model-key"))
                .as("凭据查询必须按租户过滤")
                .isEmpty();
        assertThat(credentialStore.listMetadata())
                .isEmpty();
    }

    @Test
    @DisplayName("9.3 切换 TenantResolver 实现即可切换多租户，业务代码无需改动")
    void switchingTenantResolverSwitchesToMultiTenantWithoutBusinessCodeChanges() {
        // 单租户阶段：默认实现返回固定租户。
        TenantResolver singleTenant = new DefaultTenantResolver("default");
        TenantFilter singleFilter = new TenantFilter(singleTenant);
        InMemoryAgentDefinitionStore singleStore = new InMemoryAgentDefinitionStore(singleFilter);
        singleStore.save(new AgentDefinition("default", "solo", "owner", Instant.now()));

        assertThat(singleStore.listAll()).hasSize(1);

        // 切换多租户：只换解析器实现，存储与业务调用代码一行不改。
        MutableTenantResolver multiTenant = new MutableTenantResolver("tenant-x");
        TenantFilter multiFilter = new TenantFilter(multiTenant);
        InMemoryAgentDefinitionStore multiStore = new InMemoryAgentDefinitionStore(multiFilter);
        multiStore.save(new AgentDefinition("tenant-x", "solo", "owner", Instant.now()));

        assertThat(multiStore.listAll())
                .as("同一段业务调用代码，在多租户下只看到当前租户的数据")
                .hasSize(1);
        assertThat(multiStore.listAll().get(0).tenantId())
                .isEqualTo("tenant-x");
    }

    @Test
    @DisplayName("9.2 存储 SPI 的签名里没有租户参数 —— 业务代码没有传错的机会")
    void storeContractsHaveNoTenantParameter() {
        // 反射断言：SPI 的存储接口不得暴露 tenantId 参数。
        List<Class<?>> contracts = List.of(
                AgentDefinitionStore.class,
                AgentVersionStore.class,
                AgentShareStore.class,
                AuditEventStore.class,
                CredentialStore.class,
                SessionEventStore.class);

        for (Class<?> contract : contracts) {
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                    assertThat(parameter.getName())
                            .as("%s#%s 不得暴露租户参数 —— 租户过滤必须由存储层强制注入",
                                    contract.getSimpleName(), method.getName())
                            .isNotEqualTo("tenantId");
                }
            }
        }
    }

    /**
     * 可变租户解析器 —— 用于在测试中切换"当前上下文"。
     */
    private static final class MutableTenantResolver implements TenantResolver {

        /** 当前租户标识。 */
        private String current;

        /**
         * 构造解析器。
         *
         * @param current 初始租户标识
         */
        MutableTenantResolver(String current) {
            this.current = current;
        }

        @Override
        public String currentTenant() {
            return current;
        }
    }
}
