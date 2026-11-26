package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 注册中心与运行时装配缓存的联动 —— Major 5。
 *
 * <p><b>问题背景</b>：治理面（{@link AgentRegistryService}）是<b>唯一</b>的发布入口，
 * 而 {@link AgentRuntime} 的 {@code evict(...)} 历史上<b>无人调用</b>。
 * 结果：发布 / 回滚 / 归档之后，运行时仍可能命中<b>旧的</b>装配句柄 ——
 * 回滚到曾缓存过的版本时，跑的是旧配置。
 *
 * <p>本测试把「版本指针变更 → 缓存失效」这一绑定关系钉死：
 * 治理面每次改动生效版本，都必须让运行时装配缓存失效。
 */
class AgentRegistryCacheInvalidationTest {

    /** 租户过滤守卫。 */
    private TenantFilter tenantFilter;

    /** 记录被清理过的智能体名。 */
    private RecordingHandleCache handleCache;

    /** 注册中心服务。 */
    private AgentRegistryService registryService;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        tenantFilter = new TenantFilter(resolver);
        AuditService auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        handleCache = new RecordingHandleCache();
        registryService = new AgentRegistryService(
                new InMemoryAgentDefinitionStore(tenantFilter),
                new InMemoryAgentVersionStore(tenantFilter),
                new InMemoryAgentShareStore(tenantFilter),
                tenantFilter, auditService, Clock.systemUTC(),
                new io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer(tenantFilter),
                handleCache);
    }

    @Test
    @DisplayName("Major 5 发布新版本后必须让运行时装配缓存失效")
    void publishingInvalidatesTheAssemblyCache() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");

        assertThat(handleCache.evictedNames())
                .as("发布是版本指针变更 —— 必须让运行时装配缓存失效")
                .containsExactly("customer-service");
    }

    @Test
    @DisplayName("Major 5 回滚版本后必须让运行时装配缓存失效")
    void rollingBackInvalidatesTheAssemblyCache() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");
        handleCache.evictedNames().clear();

        registryService.rollback("customer-service", "1.0.0", "ops");

        assertThat(handleCache.evictedNames())
                .as("回滚是版本指针变更 —— 必须让运行时装配缓存失效")
                .containsExactly("customer-service");
    }

    @Test
    @DisplayName("Major 5 归档版本后必须让运行时装配缓存失效")
    void archivingInvalidatesTheAssemblyCache() {
        registryService.publish("customer-service", "1.0.0", "spec: v1", "owner", "owner");
        handleCache.evictedNames().clear();

        registryService.archive("customer-service", "1.0.0", "ops");

        assertThat(handleCache.evictedNames())
                .as("归档改变了版本可用性 —— 必须让运行时装配缓存失效")
                .containsExactly("customer-service");
    }

    /**
     * 记录清理动作的缓存替身 —— 只关心「哪些智能体名被清理过」。
     */
    private static final class RecordingHandleCache implements AgentHandleCache {

        /** 被清理过的智能体名。 */
        private final List<String> evictedNames = new ArrayList<>();

        @Override
        public void evict(String agentName) {
            evictedNames.add(agentName);
        }

        /**
         * 返回被清理过的智能体名。
         *
         * @return 智能体名列表
         */
        List<String> evictedNames() {
            return evictedNames;
        }
    }
}
