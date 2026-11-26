package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.governance.AgentRegistryClient;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 注册中心对外契约的验证 —— 9.4（面向 Maven Plugin 的对接形态）。
 *
 * <p><b>为什么这条测试重要</b>：{@code agent:deploy} goal（tasks.md 8.8/8.9）
 * 依赖注册中心的对外契约。本测试证明该契约<b>已经可用</b>，
 * 而不是"将来会提供"。
 */
class AgentRegistryClientTest {

    /** 注册中心客户端。 */
    private AgentRegistryClient client;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        AuditService auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        AgentRegistryService registryService = new AgentRegistryService(
                new InMemoryAgentDefinitionStore(tenantFilter),
                new InMemoryAgentVersionStore(tenantFilter),
                new InMemoryAgentShareStore(tenantFilter),
                tenantFilter, auditService, Clock.systemUTC());
        client = new LocalAgentRegistryClient(registryService);
    }

    @Test
    @DisplayName("9.4 对外契约支持发布、回滚、归档与版本查询")
    void theRegistryContractSupportsTheFullVersionLifecycle() {
        client.publish(new AgentRegistryClient.PublishRequest(
                "deployed-agent", "1.0.0", "spec: v1", "owner", "maven-plugin"));
        client.publish(new AgentRegistryClient.PublishRequest(
                "deployed-agent", "1.1.0", "spec: v2", "owner", "maven-plugin"));

        List<AgentVersion> versions = client.versions("deployed-agent");
        assertThat(versions).hasSize(2);
        assertThat(client.currentVersion("deployed-agent").orElseThrow().version())
                .isEqualTo("1.1.0");

        client.rollback("deployed-agent", "1.0.0", "maven-plugin");
        assertThat(client.currentVersion("deployed-agent").orElseThrow().version())
                .as("回滚后当前生效版本变更")
                .isEqualTo("1.0.0");
        assertThat(client.versions("deployed-agent"))
                .as("旧版本仍可查")
                .hasSize(2);

        AgentVersion archived = client.archive("deployed-agent", "1.0.0", "maven-plugin");
        assertThat(archived.archived()).isTrue();
    }

    @Test
    @DisplayName("9.5 对外契约支持共享授权")
    void theRegistryContractSupportsSharing() {
        client.publish(new AgentRegistryClient.PublishRequest(
                "deployed-agent", "1.0.0", "spec: v1", "owner", "maven-plugin"));

        var share = client.share("deployed-agent", "1.0.0", "peer", "owner");

        assertThat(share.grantee()).isEqualTo("peer");
        assertThat(share.agentName()).isEqualTo("deployed-agent");
    }

    @Test
    @DisplayName("9.4 对外契约的签名零技术栈类型")
    void theRegistryContractSignatureHasNoTechnologyStackTypes() {
        for (java.lang.reflect.Method method : AgentRegistryClient.class.getDeclaredMethods()) {
            assertThat(method.getReturnType())
                    .as("注册中心契约不得返回 Object 擦除类型")
                    .isNotEqualTo(Object.class);
            for (java.lang.reflect.Parameter parameter : method.getParameters()) {
                String typeName = parameter.getParameterizedType().getTypeName();
                assertThat(typeName)
                        .as("注册中心契约不得依赖技术栈类型")
                        .doesNotContain("org.springframework")
                        .doesNotContain("java.sql")
                        .doesNotContain("io.agentscope")
                        .doesNotContain("com.fasterxml.jackson");
            }
        }
    }
}
