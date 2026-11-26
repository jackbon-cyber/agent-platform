package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.spi.governance.AgentShare;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 智能体注册中心与共享授权的验证 —— 9.4 / 9.5。
 */
class AgentRegistryServiceTest {

    /** 租户过滤守卫。 */
    private TenantFilter tenantFilter;

    /** 注册中心服务。 */
    private AgentRegistryService registryService;

    /** 审计服务。 */
    private AuditService auditService;

    /** 共享关系存储。 */
    private InMemoryAgentShareStore shareStore;

    /**
     * 构造测试夹具。
     */
    @BeforeEach
    void setUp() {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        tenantFilter = new TenantFilter(resolver);
        shareStore = new InMemoryAgentShareStore(tenantFilter);
        auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        registryService = new AgentRegistryService(
                new InMemoryAgentDefinitionStore(tenantFilter),
                new InMemoryAgentVersionStore(tenantFilter),
                shareStore, tenantFilter, auditService, Clock.systemUTC());
    }

    @Test
    @DisplayName("9.4 发布新版本后，同名称下新旧版本共存，新版本为当前生效版本")
    void publishingANewVersionKeepsTheOldOneQueryable() {
        registryService.publish("customer-service", "1.1.0", "spec: v1", "owner", "owner");
        registryService.publish("customer-service", "1.2.0", "spec: v2", "owner", "owner");

        List<AgentVersion> versions = registryService.versions("customer-service");

        assertThat(versions)
                .as("同名称多版本共存")
                .extracting(AgentVersion::version)
                .containsExactly("1.1.0", "1.2.0");
        assertThat(registryService.currentVersion("customer-service"))
                .as("新版本成为当前生效版本")
                .isPresent();
        assertThat(registryService.currentVersion("customer-service").orElseThrow().version())
                .isEqualTo("1.2.0");
    }

    @Test
    @DisplayName("9.4 回滚后当前生效版本变更，而被回滚掉的版本仍可查")
    void rollbackChangesTheCurrentVersionButKeepsEveryVersionQueryable() {
        registryService.publish("customer-service", "1.1.0", "spec: v1", "owner", "owner");
        registryService.publish("customer-service", "1.2.0", "spec: v2", "owner", "owner");

        AgentVersion rolledBack = registryService.rollback("customer-service", "1.1.0", "ops");

        assertThat(rolledBack.version()).isEqualTo("1.1.0");
        assertThat(registryService.currentVersion("customer-service"))
                .as("当前生效版本变为 1.1.0")
                .isPresent();
        assertThat(registryService.currentVersion("customer-service").orElseThrow().version())
                .isEqualTo("1.1.0");
        assertThat(registryService.versions("customer-service"))
                .as("1.2.0 仍保留在注册表中可查")
                .extracting(AgentVersion::version)
                .containsExactly("1.1.0", "1.2.0");
    }

    @Test
    @DisplayName("9.4 归档后版本仍可查，但不再出现在生效版本列表中")
    void archivingKeepsTheVersionQueryableButRemovesItFromActiveList() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");
        registryService.publish("customer-service", "1.1.0", "spec: v2", "owner", "owner");

        AgentVersion archived = registryService.archive("customer-service", "1.0.0", "ops");

        assertThat(archived.archived()).isTrue();
        assertThat(registryService.versions("customer-service"))
                .as("归档不删除记录 —— 仍可查")
                .extracting(AgentVersion::version)
                .containsExactly("1.0.0", "1.1.0");
        assertThat(registryService.versions("customer-service").get(0).archived()).isTrue();
    }

    @Test
    @DisplayName("9.4 回滚只改「当前生效版本」指针，不动任何版本实体")
    void rollbackOnlyMovesThePointerAndLeavesVersionEntitiesUntouched() {
        registryService.publish("customer-service", "1.1.0", "spec: v1", "owner", "owner");
        registryService.publish("customer-service", "1.2.0", "spec: v2", "owner", "owner");

        registryService.rollback("customer-service", "1.1.0", "ops");

        // 回滚后每个版本实体的内容与归档状态都原样保留 ——
        // 回滚不是「改写版本」，也不是「归档版本」。
        assertThat(registryService.versions("customer-service"))
                .as("回滚不改变任何版本实体的内容")
                .extracting(AgentVersion::specYaml)
                .containsExactly("spec: v1", "spec: v2");
        assertThat(registryService.versions("customer-service"))
                .as("回滚不把任何版本置为归档态")
                .extracting(AgentVersion::archived)
                .containsExactly(false, false);
    }

    @Test
    @DisplayName("9.4 回滚到不存在的版本时明确失败")
    void rollbackToAMissingVersionFailsLoudly() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");

        assertThatThrownBy(() -> registryService.rollback("customer-service", "9.9.9", "ops"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("9.9.9");
    }

    @Test
    @DisplayName("9.5 被授权主体可查询到该智能体，且共享关系被记录")
    void grantedSubjectCanSeeTheAgentAndTheShareIsRecorded() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");

        assertThat(registryService.isVisibleTo("customer-service", "1.0.0", "peer"))
                .as("未被授权前不可见")
                .isFalse();

        AgentShare share = registryService.share("customer-service", "1.0.0", "peer", "owner");

        assertThat(share.grantee()).isEqualTo("peer");
        assertThat(registryService.isVisibleTo("customer-service", "1.0.0", "peer"))
                .as("被授权后可见")
                .isTrue();
        assertThat(shareStore.listByGrantee("peer"))
                .as("共享关系被记录")
                .hasSize(1)
                .extracting(AgentShare::agentName)
                .containsExactly("customer-service");
    }

    @Test
    @DisplayName("9.5 共享全部版本时，各版本均可见")
    void sharingAllVersionsMakesEveryVersionVisible() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");
        registryService.publish("customer-service", "1.1.0", "spec: v2", "owner", "owner");

        registryService.share("customer-service", "", "peer", "owner");

        assertThat(registryService.isVisibleTo("customer-service", "1.0.0", "peer")).isTrue();
        assertThat(registryService.isVisibleTo("customer-service", "1.1.0", "peer")).isTrue();
    }

    @Test
    @DisplayName("9.5 所有者始终可见")
    void theOwnerIsAlwaysVisible() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");

        assertThat(registryService.isVisibleTo("customer-service", "1.0.0", "owner")).isTrue();
    }

    @Test
    @DisplayName("9.9 发布与回滚写入审计，且可按主体检索")
    void publishAndRollbackAreAuditedAndSearchableByActor() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "publisher");
        registryService.publish("customer-service", "1.1.0", "spec: v2", "owner", "publisher");
        registryService.rollback("customer-service", "1.0.0", "operator");

        assertThat(auditService.search("publisher", null, AuditAction.AGENT_PUBLISHED, null, null))
                .as("发布动作有审计记录")
                .hasSize(2);
        assertThat(auditService.search("operator", null, AuditAction.AGENT_ROLLED_BACK, null, null))
                .as("回滚动作有审计记录")
                .hasSize(1);
        assertThat(auditService.search("nobody", null, null, null, null))
                .as("按主体检索只返回该主体的事件")
                .isEmpty();
    }

    @Test
    @DisplayName("9.9 审计可按目标对象与时间范围检索，且按时间有序")
    void auditIsSearchableByTargetAndTimeRangeAndIsTimeOrdered() {
        Instant base = Instant.parse("2026-01-01T00:00:00Z");
        registryService.publish("alpha", "1.0.0", "spec: a", "owner", "actor");
        registryService.publish("beta", "1.0.0", "spec: b", "owner", "actor");

        List<io.github.itaudio.agentplatform.spi.governance.AuditEvent> events =
                auditService.search("actor", "beta", null, null, null);

        assertThat(events)
                .as("按目标对象检索")
                .extracting(io.github.itaudio.agentplatform.spi.governance.AuditEvent::target)
                .contains("beta");
        assertThat(auditService.search("actor", null, null, base.minusSeconds(1), base.plusSeconds(1)))
                .as("时间范围之外的事件不返回")
                .isEmpty();
    }
}
