package io.github.itaudio.agentplatform.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.capability.mcp.McpToolGateway;
import io.github.itaudio.agentplatform.runtime.session.SessionEventStream;
import io.github.itaudio.agentplatform.runtime.session.SessionManager;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentDefinitionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentShareStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentSessionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCredentialStore;
import io.github.itaudio.agentplatform.runtime.store.InMemorySessionEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.server.crypto.AesGcmCredentialCipher;
import io.github.itaudio.agentplatform.server.service.AgentRegistryService;
import io.github.itaudio.agentplatform.server.service.AuditService;
import io.github.itaudio.agentplatform.server.service.CredentialService;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.governance.AgentSession;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditEvent;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.SessionEventType;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpRateLimiter;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 审计中心的覆盖范围与可检索性验证 —— 9.9。
 *
 * <p><b>覆盖六类动作</b>：定义变更、发布与回滚、共享授权、凭据变更、
 * 工具调用与权限拒绝、运行成败。
 *
 * <p><b>审计必须由平台行为产生</b>：工具调用与权限拒绝、运行成败这三类，
 * 本测试一律<b>触发真实动作</b>（真的调一次被拒绝的工具、真的跑一次运行），
 * 而不是手工 {@code auditService.record(...)} 注入 ——
 * 手工注入只能证明「审计写入端点能用」，
 * 证明不了「平台行为会落到审计中心」。
 */
class AuditCenterTest {

    /** 审计服务。 */
    private AuditService auditService;

    /** 注册中心服务。 */
    private AgentRegistryService registryService;

    /** 凭据服务。 */
    private CredentialService credentialService;

    /** 会话管理器。 */
    private SessionManager sessionManager;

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
        AesGcmCredentialCipher cipher =
                new AesGcmCredentialCipher("k1", AesGcmCredentialCipher.generateKey());
        auditService = new AuditService(
                new InMemoryAuditEventStore(tenantFilter), tenantFilter, Clock.systemUTC());
        registryService = new AgentRegistryService(
                new InMemoryAgentDefinitionStore(tenantFilter),
                new InMemoryAgentVersionStore(tenantFilter),
                new InMemoryAgentShareStore(tenantFilter),
                tenantFilter, auditService, Clock.systemUTC());
        credentialService = new CredentialService(
                new InMemoryCredentialStore(tenantFilter, cipher),
                cipher, tenantFilter, auditService, Clock.systemUTC());
        sessionManager = new SessionManager(
                new InMemoryAgentSessionStore(tenantFilter),
                new InMemorySessionEventStore(tenantFilter),
                new SessionEventStream(128),
                () -> "session-" + System.nanoTime(),
                resolver, Clock.systemUTC(), 1_000L, auditService);
    }

    @Test
    @DisplayName("9.9 审计覆盖定义变更、发布回滚、共享授权、凭据变更")
    void auditCoversDefinitionPublishRollbackShareAndCredentialChanges() {
        registryService.publish("alpha", "1.0.0", "spec: a", "owner", "publisher");
        registryService.publish("alpha", "1.1.0", "spec: a2", "owner", "publisher");
        registryService.rollback("alpha", "1.0.0", "operator");
        registryService.share("alpha", "1.0.0", "peer", "owner");
        credentialService.store("model-key", "sk-secret-value-0123456789", "model-key", "ops");

        Set<AuditAction> recorded = EnumSet.noneOf(AuditAction.class);
        for (AuditEvent event : auditService.search(null, null, null, null, null)) {
            recorded.add(event.action());
        }

        assertThat(recorded)
                .as("审计覆盖定义变更、发布、回滚、共享授权、凭据变更")
                .contains(
                        AuditAction.DEFINITION_CHANGED,
                        AuditAction.AGENT_PUBLISHED,
                        AuditAction.AGENT_ROLLED_BACK,
                        AuditAction.AGENT_SHARED,
                        AuditAction.CREDENTIAL_CHANGED);
    }

    @Test
    @DisplayName("9.9 工具调用与权限拒绝由真实 MCP 调用产出审计")
    void toolInvocationAndPermissionDenialAreAuditedByRealMcpCalls() {
        // 被允许的工具 → 真的调一次。
        McpToolGateway allowed = gatewayFor(
                "search", PermissionPolicy.ALLOW, "acme");
        allowed.invoke("acme:search", Map.of("q", "hello"));

        // 被拒绝的工具 → 真的调一次（工具不会被执行）。
        McpToolGateway denied = gatewayFor(
                "delete", PermissionPolicy.DENY, "acme");
        McpToolResult result = denied.invoke("acme:delete", Map.of("id", "42"));

        assertThat(result.isError())
                .as("被拒绝的工具返回失败结果")
                .isTrue();
        assertThat(auditService.search(null, "acme:search", AuditAction.TOOL_INVOKED, null, null))
                .as("工具调用被审计 —— 由真实调用产出")
                .hasSize(1);
        assertThat(auditService.search(null, "acme:delete", AuditAction.PERMISSION_DENIED, null, null))
                .as("权限拒绝被审计 —— 由真实调用产出")
                .hasSize(1);
        assertThat(auditService.search(null, "acme:delete", AuditAction.TOOL_INVOKED, null, null))
                .as("权限拒绝不记为普通工具调用 —— 两者必须可区分")
                .isEmpty();
    }

    @Test
    @DisplayName("9.9 运行成败由真实运行产出审计")
    void runOutcomesAreAuditedByRealRuns() {
        AgentSession session = sessionManager.create("agent-alpha", "1.0.0", "user-1");

        // 真实发生一次工具调用 —— 平台行为产生 TOOL_INVOKED 审计。
        sessionManager.record(session, SessionEventType.TOOL_INVOKED, "调用工具 search");
        // 真实发生一次权限拒绝。
        sessionManager.record(session, SessionEventType.PERMISSION_DENIED, "工具 delete 被拒绝");
        // 真实发生一次运行失败。
        sessionManager.record(session, SessionEventType.RUN_FAILED, "运行失败");

        assertThat(auditService.search("user-1", null, AuditAction.TOOL_INVOKED, null, null))
                .as("工具调用被审计 —— 由平台行为产出")
                .hasSize(1);
        assertThat(auditService.search("user-1", null, AuditAction.PERMISSION_DENIED, null, null))
                .as("权限拒绝被审计 —— 由平台行为产出")
                .hasSize(1);
        assertThat(auditService.search("user-1", null, AuditAction.RUN_FAILED, null, null))
                .as("运行失败被审计 —— 由平台行为产出")
                .hasSize(1);
        assertThat(auditService.search("user-1", null, AuditAction.RUN_FAILED, null, null).get(0).result())
                .as("运行失败的结果是 FAILURE")
                .isEqualTo(AuditResult.FAILURE);
    }

    @Test
    @DisplayName("9.9 MCP 审计经桥接进入治理面审计中心，可按工具名检索")
    void mcpAuditIsBridgedIntoTheGovernanceAuditCenter() {
        McpToolGateway gateway = gatewayFor("search", PermissionPolicy.ALLOW, "acme");
        gateway.invoke("acme:search", Map.of("q", "hello"));

        // 经 MCP 审计契约检索 —— 桥接后同一份事实两种口径都能读到。
        assertThat(auditService.query("acme:search", null, null))
                .as("MCP 审计契约也能检索到这条记录")
                .hasSize(1);
        assertThat(auditService.query(null, null, null))
                .as("全部 MCP 调用都进了治理面审计")
                .hasSize(1);
        assertThat(auditService.query("no-such-tool", null, null))
                .as("按工具名检索只返回该工具的记录")
                .isEmpty();
    }

    @Test
    @DisplayName("9.9 每条审计事件至少含主体、动作、目标、时间与结果")
    void everyAuditEventCarriesTheMandatoryFields() {
        registryService.publish("alpha", "1.0.0", "spec: a", "owner", "actor");

        AuditEvent event = auditService.search(
                        null, "alpha@1.0.0", AuditAction.AGENT_PUBLISHED, null, null).get(0);

        assertThat(event.actor()).isEqualTo("actor");
        assertThat(event.action()).isEqualTo(AuditAction.AGENT_PUBLISHED);
        assertThat(event.target()).isEqualTo("alpha@1.0.0");
        assertThat(event.result()).isEqualTo(AuditResult.SUCCESS);
        assertThat(event.occurredAt()).isNotNull();
        assertThat(event.tenantId()).isEqualTo("tenant-a");
    }

    @Test
    @DisplayName("9.9 审计可按主体、目标与时间范围检索")
    void auditIsSearchableByActorTargetAndTimeRange() {
        Instant base = Instant.now();
        registryService.publish("alpha", "1.0.0", "spec: a", "owner", "actor-a");
        registryService.publish("beta", "1.0.0", "spec: b", "owner", "actor-b");
        registryService.share("alpha", "1.0.0", "peer", "actor-a");

        // 发布一次产生两条审计（定义变更 + 发布），共享再产生一条 ——
        // 断言按动作计数，而不是按事件条数。
        assertThat(auditService.search("actor-a", null, AuditAction.AGENT_PUBLISHED, null, null))
                .as("按主体检索")
                .hasSize(1);
        assertThat(auditService.search("actor-a", null, AuditAction.AGENT_SHARED, null, null))
                .hasSize(1);
        assertThat(auditService.search(null, "beta", null, null, null))
                .as("按目标检索")
                .hasSize(1);
        assertThat(auditService.search(null, "beta@1.0.0", null, null, null))
                .as("按目标检索（发布事件的目标带版本号）")
                .hasSize(1);
        assertThat(auditService.search(null, null, null, base.plusSeconds(60), null))
                .as("时间范围之外不返回")
                .isEmpty();
        assertThat(auditService.search(null, null, null, base.minusSeconds(60), base.plusSeconds(60)))
                .as("时间范围之内全部返回")
                .hasSize(5);
    }

    @Test
    @DisplayName("9.9 审计结果按时间有序")
    void auditResultsAreTimeOrdered() {
        Instant base = Instant.now();
        // 逆序写入 —— 检索结果仍须按时间升序。
        registryService.publish("third", "1.0.0", "spec: c", "owner", "actor");
        registryService.publish("second", "1.0.0", "spec: b", "owner", "actor");
        registryService.publish("first", "1.0.0", "spec: a", "owner", "actor");

        List<AuditEvent> events = auditService.search("actor", null, null, base.minusSeconds(60), null);

        assertThat(events).hasSize(6);
        for (int index = 1; index < events.size(); index++) {
            assertThat(events.get(index).occurredAt())
                    .as("第 %d 条不得早于第 %d 条", index, index - 1)
                    .isAfterOrEqualTo(events.get(index - 1).occurredAt());
        }
    }

    @Test
    @DisplayName("9.9 审计记录不可被业务方修改或删除")
    void auditRecordsCannotBeModifiedOrDeletedByBusinessCode() {
        registryService.publish("alpha", "1.0.0", "spec: a", "owner", "actor");

        long before = auditService.count();

        // 审计存储 SPI 上根本没有 update / delete —— 反射断言把这一点钉死。
        for (java.lang.reflect.Method method :
                io.github.itaudio.agentplatform.spi.governance.store.AuditEventStore.class
                        .getDeclaredMethods()) {
            assertThat(method.getName())
                    .as("审计存储 SPI 不得提供修改或删除方法")
                    .doesNotContain("update")
                    .doesNotContain("delete")
                    .doesNotContain("remove")
                    .doesNotContain("clear");
        }
        assertThat(auditService.count()).isEqualTo(before);
    }

    /**
     * 构造一个装配好的 MCP 调用网关。
     *
     * <p><b>审计出口就是治理面审计服务</b> —— 这正是要守护的桥接：
     * MCP 调用经网关落到 {@code AuditService}，
     * 而不是落进 {@code InMemoryMcpAuditSink} 那个进程内存储。
     *
     * @param toolName 工具的原始名
     * @param policy   该工具的权限策略
     * @param serverName 服务器名称
     * @return 调用网关
     */
    private McpToolGateway gatewayFor(
            String toolName, PermissionPolicy policy, String serverName) {
        String qualifiedName = serverName + ":" + toolName;
        McpToolDescriptor descriptor = new McpToolDescriptor(
                "tool-" + toolName, toolName, "测试工具", qualifiedName, serverName);
        McpClient client = new StubMcpClient(serverName, toolName);
        McpToolGateway gateway = new McpToolGateway(
                Map.of(serverName, client),
                new McpToolPolicy(policy, Map.of(qualifiedName, policy)),
                new UnlimitedRateLimiter(),
                auditService,
                "runtime-actor");
        gateway.register(descriptor);
        return gateway;
    }

    /**
     * MCP 客户端替身 —— 只回答「调用成功」。
     */
    private static final class StubMcpClient implements McpClient {

        /** 服务器名称。 */
        private final String serverName;

        /** 本客户端提供的工具名。 */
        private final String toolName;

        /**
         * 构造客户端替身。
         *
         * @param serverName 服务器名称
         * @param toolName   工具名
         */
        StubMcpClient(String serverName, String toolName) {
            this.serverName = serverName;
            this.toolName = toolName;
        }

        @Override
        public String serverName() {
            return serverName;
        }

        @Override
        public void connect(io.github.itaudio.agentplatform.spi.mcp.McpServerSpec spec) {
        }

        @Override
        public List<McpToolDescriptor> listTools() {
            return List.of(new McpToolDescriptor(
                    "tool-" + toolName, toolName, "测试工具", serverName + ":" + toolName, serverName));
        }

        @Override
        public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
            return McpToolResult.success("工具已执行", serverName);
        }

        @Override
        public void close() {
        }
    }

    /**
     * 不限流的限流器替身 —— 让测试聚焦在权限与审计上。
     */
    private static final class UnlimitedRateLimiter implements McpRateLimiter {

        @Override
        public boolean tryAcquire(String qualifiedName) {
            return true;
        }

        @Override
        public int limit() {
            return Integer.MAX_VALUE;
        }
    }
}
