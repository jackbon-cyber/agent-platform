package io.github.itaudio.agentplatform.core.capability.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.mcp.InMemoryMcpAuditSink;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditRecord;
import io.github.itaudio.agentplatform.spi.mcp.McpCallStatus;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpClientFactory;
import io.github.itaudio.agentplatform.spi.mcp.McpRateLimiter;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import io.github.itaudio.agentplatform.spi.mcp.McpTransport;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 客户端能力的行为守护 —— 覆盖 tasks.md §6.1–6.7。
 *
 * <p><b>能力是入口，不是转发器</b>：本测试类全程经
 * {@link McpClientCapability} 自身的入口断言
 * （{@code availableTools} / {@code invoke} / {@code auditRecords}），
 * 不绕到 {@link McpClient} 替身去测。
 */
class McpClientCapabilityTest {

    // ---- 6.1 声明与连接 --------------------------------------------------------------

    @Test
    @DisplayName("6.1 声明的外部服务器在装配期建立连接，其工具进入可用工具集")
    void declaredServersAreConnectedAtAssemblyTime() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search", "fetch"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("transport", "STREAMABLE_HTTP"))),
                Map.of())), builder);

        assertThat(capability.connectedServers()).containsExactly("acme");
        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("search", "fetch");
        assertThat(client.connectedSpecs).hasSize(1);
        assertThat(client.connectedSpecs.get(0).transport()).isEqualTo(McpTransport.STREAMABLE_HTTP);
        // 工具真的进了构建器 —— 不是只在自己的类里记一笔。
        assertThat(builder.mcpTools).hasSize(2);
    }

    @Test
    @DisplayName("6.2 必需的服务器连接失败时装配期失败，并指明是哪个服务器")
    void requiredServerFailureFailsAssemblyAndNamesTheServer() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        client.failOnConnect = true;
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        assertThatThrownBy(() -> capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("required", true))),
                Map.of())), builder))
                .isInstanceOf(McpConnectionException.class)
                .hasMessageContaining("acme");
    }

    @Test
    @DisplayName("6.2 装配失败不留残留：能力回到未装配态，入口不可用")
    void failedAssemblyLeavesNoResidue() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        client.failOnConnect = true;
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        assertThatThrownBy(() -> capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("required", true))),
                Map.of())), builder))
                .isInstanceOf(McpConnectionException.class);

        assertThat(capability.assembled()).isFalse();
        assertThat(capability.availableTools()).isEmpty();
        assertThatThrownBy(() -> capability.invoke("search", Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未被装配");
    }

    @Test
    @DisplayName("6.3 非必需服务器连接失败时记录失败，其余服务器继续运行")
    void optionalServerFailureIsRecordedAndOthersContinue() {
        FakeMcpClient failing = new FakeMcpClient("broken", List.of());
        failing.failOnConnect = true;
        FakeMcpClient working = new FakeMcpClient("acme", List.of("search"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(failing, working)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(
                        integration("broken", "http://broken/mcp", Map.of("required", false)),
                        integration("acme", "http://acme/mcp", Map.of("required", false))),
                Map.of())), builder);

        assertThat(capability.connectedServers()).containsExactly("acme");
        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("search");
        // 失败必定被记录 —— 不静默忽略。
        assertThat(sink.all())
                .anySatisfy(record -> {
                    assertThat(record.toolName()).contains("broken");
                    assertThat(record.resultStatus()).isEqualTo(McpCallStatus.ERROR);
                });
    }

    // ---- 6.4/6.5 工具筛选与命名空间 ----------------------------------------------------

    @Test
    @DisplayName("6.4 被禁用的工具不注册，同服务器的其余工具正常注册")
    void disabledToolsAreNotRegistered() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search", "fetch"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("disabledTools", List.of("search")))), builder);

        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("fetch");
    }

    @Test
    @DisplayName("6.5 命名空间前缀生效：注册名与调用名都是带前缀的名字")
    void namespacePrefixAppliesToBothRegistrationAndInvocation() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("namespace", "acme"))),
                Map.of())), builder);

        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("acme_search");
        assertThat(builder.mcpTools.get(0).qualifiedName()).isEqualTo("acme_search");

        // 调用时使用带前缀的名称 —— 且前缀名确实被服务器侧还原成原名。
        McpToolResult result = capability.invoke("acme_search", Map.of("q", "x"));
        assertThat(result.isError()).isFalse();
        assertThat(client.lastInvokedName).isEqualTo("search");
    }

    @Test
    @DisplayName("6.5 工具重名时拒绝注册并指明冲突的工具名")
    void duplicateToolNamesAreRejectedWithTheConflictingName() {
        FakeMcpClient first = new FakeMcpClient("a", List.of("search"));
        FakeMcpClient second = new FakeMcpClient("b", List.of("search"));
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(first, second)), new InMemoryMcpAuditSink());
        RecordingBuilder builder = new RecordingBuilder();

        assertThatThrownBy(() -> capability.apply(context(spec(
                List.of(
                        integration("a", "http://a/mcp", Map.of()),
                        integration("b", "http://b/mcp", Map.of())),
                Map.of())), builder))
                .isInstanceOf(McpToolConflictException.class)
                .hasMessageContaining("search");
    }

    @Test
    @DisplayName("6.5 MCP 工具名与智能体自身声明的工具重名时同样拒绝注册")
    void mcpToolCollidingWithDeclaredToolIsRejected() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        AgentSpec spec = new AgentSpec(
                "v1", "Agent", new Metadata("a", "1.0.0", "d", "o"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "", List.of(), List.of(new ToolSpec("search", "ALLOW", Map.of())),
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));

        assertThatThrownBy(() -> capability.apply(context(spec), builder))
                .isInstanceOf(McpToolConflictException.class)
                .hasMessageContaining("search");
    }

    // ---- 6.6 权限策略 ---------------------------------------------------------------

    @Test
    @DisplayName("6.6 拒绝策略的 MCP 工具不被执行，且审计记录被拒结论")
    void deniedToolsAreNotExecutedAndAreAudited() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(client)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("perToolPolicy", Map.of("search", "DENY")))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("DENY");
        // 关键断言：工具根本没有被调用。
        assertThat(client.invocations).isEmpty();

        List<McpAuditRecord> records = sink.query("search", null, null);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).resultStatus()).isEqualTo(McpCallStatus.PERMISSION_DENIED);
        assertThat(records.get(0).subject()).isEqualTo("tenant-a");
    }

    @Test
    @DisplayName("6.6 带命名空间时，按原始工具名写的拒绝策略同样命中（被拒绝的工具不被执行）")
    void perToolPolicyDeniesByOriginalNameUnderNamespace() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(client)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        // 服务器带命名空间 ns —— 工具的调用名是 ns_search，原始名是 search。
        // 用户在配置里写的是原始名（他看定义时只知道原始名）。
        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("namespace", "ns"))),
                Map.of("perToolPolicy", Map.of("search", "DENY")))), builder);

        // 工具确实以带前缀的调用名注册 —— 这正是缺陷此前不触发的条件。
        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("ns_search");

        McpToolResult result = capability.invoke("ns_search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("DENY");
        // 关键断言：工具根本没有被调用。
        assertThat(client.invocations).isEmpty();

        List<McpAuditRecord> records = sink.query("ns_search", null, null);
        assertThat(records).hasSize(1);
        assertThat(records.get(0).resultStatus()).isEqualTo(McpCallStatus.PERMISSION_DENIED);
    }

    @Test
    @DisplayName("6.6 带命名空间时，按原始工具名写的询问策略同样命中")
    void perToolPolicyApprovalMatchesByOriginalNameUnderNamespace() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("namespace", "ns"))),
                Map.of("perToolPolicy", Map.of("search", "REQUIRE_APPROVAL")))), builder);

        McpToolResult result = capability.invoke("ns_search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("REQUIRE_APPROVAL");
        assertThat(client.invocations).isEmpty();
    }

    @Test
    @DisplayName("6.6 带命名空间时，按调用名写的策略同样命中（两种口径都认）")
    void perToolPolicyDeniesByQualifiedNameUnderNamespace() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("namespace", "ns"))),
                Map.of("perToolPolicy", Map.of("ns_search", "DENY")))), builder);

        McpToolResult result = capability.invoke("ns_search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(client.invocations).isEmpty();
    }

    @Test
    @DisplayName("6.6 带命名空间时，原始名与调用名指向同一工具的策略不冲突")
    void originalAndQualifiedNamesShareOnePolicyUnderNamespace() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        // 原始名写 ALLOW、调用名写 DENY —— 归一后调用名的 DENY 覆盖原始名的 ALLOW。
        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of("namespace", "ns"))),
                Map.of("perToolPolicy", Map.of("search", "ALLOW", "ns_search", "DENY")))), builder);

        McpToolResult result = capability.invoke("ns_search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(client.invocations).isEmpty();
    }

    @Test
    @DisplayName("6.6 始终询问的工具在获得审批前同样不执行")
    void approvalRequiredToolsAreNotExecutedBeforeApproval() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("perToolPolicy", Map.of("search", "REQUIRE_APPROVAL")))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("REQUIRE_APPROVAL");
        assertThat(client.invocations).isEmpty();
    }

    @Test
    @DisplayName("6.6 始终允许的工具照常执行")
    void allowedToolsAreExecuted() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("defaultPolicy", "ALLOW"))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isFalse();
        assertThat(client.invocations).hasSize(1);
    }

    @Test
    @DisplayName("6.6 声明了 permission 能力时，MCP 工具的缺省策略跟随它（缺省 DENY）")
    void defaultPolicyFollowsPermissionCapabilityDefault() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        // 同时声明 permission（缺省 DENY）与 mcp.client（未显式配置 defaultPolicy）。
        capability.apply(context(specWithCapabilities(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                List.of(
                        new CapabilitySpec("permission", Map.of()),
                        new CapabilitySpec("mcp.client", Map.of())))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(result.content()).contains("DENY");
        assertThat(client.invocations).isEmpty();
    }

    @Test
    @DisplayName("6.6 显式配置的 mcp.client.defaultPolicy 优先于 permission 的缺省")
    void explicitDefaultPolicyOverridesPermissionDefault() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(specWithCapabilities(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                List.of(
                        new CapabilitySpec("permission", Map.of()),
                        new CapabilitySpec("mcp.client", Map.of("defaultPolicy", "ALLOW"))))),
                builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isFalse();
        assertThat(client.invocations).hasSize(1);
    }

    @Test
    @DisplayName("6.6 permission 的 defaultPolicy 被显式配置为 ALLOW 时，MCP 工具跟随放行")
    void defaultPolicyFollowsExplicitPermissionAllow() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(specWithCapabilities(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                List.of(
                        new CapabilitySpec("permission", Map.of("defaultPolicy", "ALLOW")),
                        new CapabilitySpec("mcp.client", Map.of())))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isFalse();
        assertThat(client.invocations).hasSize(1);
    }

    @Test
    @DisplayName("6.6 未声明 permission 能力时，MCP 工具缺省放行（不存在统一权限体系预期）")
    void defaultPolicyIsAllowWhenPermissionCapabilityAbsent() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of())), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isFalse();
        assertThat(client.invocations).hasSize(1);
    }

    @Test
    @DisplayName("6.6 缺省策略跟随 permission 的结论与能力装配顺序无关")
    void defaultPolicyFollowsPermissionRegardlessOfCapabilityOrder() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        // permission 声明在后 —— 实现不依赖能力装配顺序。
        capability.apply(context(specWithCapabilities(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                List.of(
                        new CapabilitySpec("mcp.client", Map.of()),
                        new CapabilitySpec("permission", Map.of())))), builder);

        McpToolResult result = capability.invoke("search", Map.of("q", "x"));

        assertThat(result.isError()).isTrue();
        assertThat(client.invocations).isEmpty();
    }

    // ---- 6.6 调用审计 ---------------------------------------------------------------

    @Test
    @DisplayName("6.6 每次调用都记录审计：主体、工具名、参数摘要、结果状态与时间")
    void everyInvocationIsAudited() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(client)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of())), builder);

        Instant before = Instant.now().minusSeconds(1);
        capability.invoke("search", Map.of("q", "hello"));
        Instant after = Instant.now().plusSeconds(1);

        List<McpAuditRecord> records = sink.query("search", before, after);
        assertThat(records).hasSize(1);
        McpAuditRecord record = records.get(0);
        assertThat(record.subject()).isEqualTo("tenant-a");
        assertThat(record.toolName()).isEqualTo("search");
        assertThat(record.parameterSummary()).contains("q=hello");
        assertThat(record.resultStatus()).isEqualTo(McpCallStatus.SUCCESS);
        assertThat(record.occurredAt()).isBetween(before, after);
    }

    @Test
    @DisplayName("6.6 审计记录可按工具名与时间检索")
    void auditRecordsAreRetrievableByToolNameAndTime() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search", "fetch"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(client)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of())), builder);

        capability.invoke("search", Map.of("q", "a"));
        capability.invoke("fetch", Map.of("u", "b"));

        assertThat(capability.auditRecords("search", null, null)).hasSize(1);
        assertThat(capability.auditRecords("fetch", null, null)).hasSize(1);
        assertThat(capability.auditRecords(null, null, null)).hasSize(2);
    }

    // ---- 6.7 限流 -------------------------------------------------------------------

    @Test
    @DisplayName("6.7 超过速率限制的调用被拒绝并返回可区分的限流错误")
    void callsBeyondRateLimitAreRejectedWithDistinguishableError() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(client)), sink);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("rateLimit", 2, "rateLimitWindowSeconds", 60))), builder);

        capability.invoke("search", Map.of());
        capability.invoke("search", Map.of());

        assertThatThrownBy(() -> capability.invoke("search", Map.of()))
                .isInstanceOf(McpRateLimiter.McpRateLimitExceededException.class)
                .hasMessageContaining("search");
        // 第三次调用没有真正到达服务器。
        assertThat(client.invocations).hasSize(2);

        assertThat(sink.query("search", null, null))
                .anySatisfy(record ->
                        assertThat(record.resultStatus()).isEqualTo(McpCallStatus.RATE_LIMITED));
    }

    @Test
    @DisplayName("6.7 限流不影响同一智能体的其他工具调用")
    void rateLimitDoesNotAffectOtherTools() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search", "fetch"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("rateLimit", 1, "rateLimitWindowSeconds", 60))), builder);

        capability.invoke("search", Map.of());
        assertThatThrownBy(() -> capability.invoke("search", Map.of()))
                .isInstanceOf(McpRateLimiter.McpRateLimitExceededException.class);

        // 另一个工具不受影响。
        McpToolResult other = capability.invoke("fetch", Map.of());
        assertThat(other.isError()).isFalse();
    }

    // ---- 配置键真生效 ----------------------------------------------------------------

    @Test
    @DisplayName("配置键真生效：rateLimit / timeoutMillis / initializationTimeoutMillis 落到真实行为")
    void configurationKeysActuallyTakeEffect() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of(
                        "rateLimit", 3,
                        "rateLimitWindowSeconds", 120,
                        "timeoutMillis", 1234,
                        "initializationTimeoutMillis", 5678))), builder);

        assertThat(capability.rateLimiter().limit()).isEqualTo(3);
        // 超时真的落到了服务器声明上。
        assertThat(client.connectedSpecs.get(0).timeoutMillis()).isEqualTo(1234L);
        assertThat(client.connectedSpecs.get(0).initializationTimeoutMillis()).isEqualTo(5678L);
    }

    @Test
    @DisplayName("配置键真生效：servers 决定启用哪些集成声明")
    void serversKeySelectsWhichIntegrationsAreEnabled() {
        FakeMcpClient first = new FakeMcpClient("a", List.of("t1"));
        FakeMcpClient second = new FakeMcpClient("b", List.of("t2"));
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(first, second)), new InMemoryMcpAuditSink());
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(
                        integration("a", "http://a/mcp", Map.of()),
                        integration("b", "http://b/mcp", Map.of())),
                Map.of("servers", List.of("a")))), builder);

        assertThat(capability.connectedServers()).containsExactly("a");
    }

    @Test
    @DisplayName("配置键真生效：namespace 落到每个服务器的调用名上")
    void namespaceKeyAppliesToEveryServer() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("namespace", "ns"))), builder);

        assertThat(capability.availableTools())
                .extracting(McpToolDescriptor::qualifiedName)
                .containsExactly("ns_search");
    }

    @Test
    @DisplayName("配置键真生效：onServerFailure=BLOCK 时非必需服务器的失败也阻断装配")
    void onServerFailureBlockStopsAssembly() {
        FakeMcpClient failing = new FakeMcpClient("broken", List.of());
        failing.failOnConnect = true;
        FakeMcpClient working = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = new McpClientCapability(
                new MultiClientFactory(List.of(failing, working)), new InMemoryMcpAuditSink());
        RecordingBuilder builder = new RecordingBuilder();

        assertThatThrownBy(() -> capability.apply(context(spec(
                List.of(
                        integration("broken", "http://broken/mcp", Map.of("required", false)),
                        integration("acme", "http://acme/mcp", Map.of("required", false))),
                Map.of("onServerFailure", "BLOCK"))), builder))
                .isInstanceOf(McpConnectionException.class)
                .hasMessageContaining("broken");
    }

    @Test
    @DisplayName("非法配置在装配期被拒绝（不留可运行实例）")
    void invalidConfigurationIsRejectedAtAssemblyTime() {
        McpClientCapability capability = capabilityWith(new FakeMcpClient("acme", List.of("search")));
        RecordingBuilder builder = new RecordingBuilder();

        assertThatThrownBy(() -> capability.validate(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("transport", "WEBSOCKET")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("传输方式");

        assertThatThrownBy(() -> capability.validate(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("perToolPolicy", Map.of("t", "MAYBE"))))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("权限策略");

        assertThatThrownBy(() -> capability.validate(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of("rateLimit", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rateLimit");
    }

    @Test
    @DisplayName("未声明该能力时所有入口不可用（未声明即无 MCP 行为）")
    void undeclaredCapabilityIsInert() {
        McpClientCapability capability = capabilityWith(new FakeMcpClient("acme", List.of("search")));

        assertThat(capability.assembled()).isFalse();
        // 查询语义：未装配时可用工具集为空。
        assertThat(capability.availableTools()).isEmpty();
        assertThat(capability.connectedServers()).isEmpty();
        // 动作语义：未装配时调用必须失败。
        assertThatThrownBy(() -> capability.invoke("search", Map.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.auditRecords(null, null, null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("重复装配时能力状态按装配周期刷新（上一轮的连接不被复用）")
    void assemblyStateIsRefreshedBetweenAssemblies() {
        FakeMcpClient client = new FakeMcpClient("acme", List.of("search"));
        McpClientCapability capability = capabilityWith(client);
        RecordingBuilder builder = new RecordingBuilder();

        capability.apply(context(spec(
                List.of(integration("acme", "http://acme/mcp", Map.of())),
                Map.of())), builder);
        assertThat(capability.availableTools()).hasSize(1);

        capability.onAssemblyStart();
        assertThat(capability.assembled()).isFalse();
        assertThat(capability.availableTools()).isEmpty();
    }

    // ---- 夹具 -----------------------------------------------------------------------

    /**
     * 构造一个只含 {@code mcp.client} 能力声明的智能体定义。
     *
     * @param integrations 集成声明
     * @param config       能力配置
     * @return 智能体定义
     */
    private static AgentSpec spec(List<IntegrationSpec> integrations, Map<String, Object> config) {
        return specWithCapabilities(
                integrations, List.of(new CapabilitySpec("mcp.client", config)));
    }

    /**
     * 构造一个带任意能力声明集合的智能体定义。
     *
     * @param integrations 集成声明
     * @param capabilities 能力声明
     * @return 智能体定义
     */
    private static AgentSpec specWithCapabilities(
            List<IntegrationSpec> integrations, List<CapabilitySpec> capabilities) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("mcp-agent", "1.0.0", "描述", "负责人"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "你是助手",
                capabilities,
                List.of(),
                integrations,
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /**
     * 构造一个 MCP 集成声明。
     *
     * @param id       集成标识
     * @param endpoint 地址
     * @param config   集成配置
     * @return 集成声明
     */
    private static IntegrationSpec integration(String id, String endpoint, Map<String, Object> config) {
        return new IntegrationSpec(id, "mcp", endpoint, Boolean.TRUE, config);
    }

    /**
     * 构造一个带审计出口与租户的能力执行上下文。
     *
     * @param spec 智能体定义
     * @return 能力执行上下文
     */
    private static CapabilityContext context(AgentSpec spec) {
        return new StubContext(spec);
    }

    /**
     * 以给定客户端创建能力。
     *
     * @param client 客户端替身
     * @return 能力
     */
    private static McpClientCapability capabilityWith(McpClient client) {
        return new McpClientCapability(
                new MultiClientFactory(List.of(client)), new InMemoryMcpAuditSink());
    }

    /**
     * 记录 MCP 工具注册情况的构建器替身。
     */
    private static final class RecordingBuilder implements PlatformAgentBuilder {

        /** 注册的 MCP 工具。 */
        private final List<McpToolDescriptor> mcpTools = new ArrayList<>();

        @Override
        public PlatformAgentBuilder mcpTools(List<McpToolDescriptor> tools, McpToolInvoker invoker) {
            this.mcpTools.addAll(tools);
            return this;
        }

        @Override
        public AgentBuilder name(String name) {
            return this;
        }

        @Override
        public AgentBuilder sysPrompt(String sysPrompt) {
            return this;
        }

        @Override
        public AgentBuilder model(String model) {
            return this;
        }

        @Override
        public AgentBuilder tool(String toolId, CapabilityConfig config) {
            return this;
        }

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
            return this;
        }

        @Override
        public PlatformAgentBuilder permissionPolicy(
                PermissionPolicy policy,
                Map<String, PermissionPolicy> perTool,
                List<String> knownTools) {
            return this;
        }

        @Override
        public PlatformAgentBuilder tracing() {
            return this;
        }

        @Override
        public PlatformAgentBuilder onAgentReady(Runnable hook) {
            return this;
        }

        @Override
        public ShortTermMemoryPort shortTermMemory() {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkingMemoryPort workingMemory(TaskMemoryStore store) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * 能力执行上下文的最小替身。
     */
    private static final class StubContext implements CapabilityContext {

        /** 智能体定义。 */
        private final AgentSpec spec;

        StubContext(AgentSpec spec) {
            this.spec = spec;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-a";
        }

        @Override
        public CapabilityAudit audit() {
            return (action, detail) -> {
            };
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.of();
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return this;
        }
    }

    /**
     * 按服务器名称分发的客户端工厂替身。
     */
    private static final class MultiClientFactory implements McpClientFactory {

        /** 可用客户端。 */
        private final List<McpClient> clients;

        MultiClientFactory(List<McpClient> clients) {
            this.clients = List.copyOf(clients);
        }

        @Override
        public McpClient create(McpServerSpec spec) {
            for (McpClient client : clients) {
                if (client.serverName().equals(spec.name())) {
                    return client;
                }
            }
            throw new McpClient.McpClientException("没有匹配的客户端: " + spec.name());
        }

        @Override
        public Set<McpTransport> supportedTransports() {
            return Set.of(McpTransport.STREAMABLE_HTTP, McpTransport.SSE, McpTransport.STDIO);
        }
    }

    /**
     * 可控的 MCP 客户端替身。
     */
    private static class FakeMcpClient implements McpClient {

        /** 服务器名称。 */
        private final String serverName;

        /** 提供的工具名。 */
        private final List<String> toolNames;

        /** 连接时记录的声明。 */
        private final List<McpServerSpec> connectedSpecs = new ArrayList<>();

        /** 实际发生的调用。 */
        private final List<String> invocations = new ArrayList<>();

        /** 是否在连接时失败。 */
        boolean failOnConnect;

        /** 最近一次调用的原始工具名。 */
        String lastInvokedName;

        FakeMcpClient(String serverName, List<String> toolNames) {
            this.serverName = serverName;
            this.toolNames = List.copyOf(toolNames);
        }

        @Override
        public String serverName() {
            return serverName;
        }

        @Override
        public void connect(McpServerSpec spec) {
            if (failOnConnect) {
                throw new McpClient.McpClientException("连接被拒绝");
            }
            connectedSpecs.add(spec);
        }

        @Override
        public List<McpToolDescriptor> listTools() {
            McpServerSpec connected = connectedSpecs.isEmpty() ? null : connectedSpecs.get(0);
            String namespace = connected == null ? "" : connected.namespace();
            List<McpToolDescriptor> descriptors = new ArrayList<>();
            for (String toolName : toolNames) {
                String qualified = namespace == null || namespace.isEmpty()
                        ? toolName
                        : namespace + "_" + toolName;
                descriptors.add(new McpToolDescriptor(
                        serverName + "/" + toolName, toolName, "描述", qualified, serverName));
            }
            return descriptors;
        }

        @Override
        public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
            invocations.add(qualifiedName);
            McpServerSpec connected = connectedSpecs.isEmpty() ? null : connectedSpecs.get(0);
            String namespace = connected == null ? "" : connected.namespace();
            String prefix = namespace == null || namespace.isEmpty() ? "" : namespace + "_";
            lastInvokedName = qualifiedName.startsWith(prefix)
                    ? qualifiedName.substring(prefix.length())
                    : qualifiedName;
            return McpToolResult.success("ok", serverName);
        }

        @Override
        public void close() {
        }
    }
}
