package io.github.itaudio.agentplatform.spi.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 契约的语义守护 —— 守住 spi 层 MCP 契约的行为承诺。
 *
 * <p><b>为什么这层要有测试</b>：MCP 契约承载了四条硬约束 ——
 * 原名与调用名分离、治理三件套唯一入口、拒绝与限流可区分、限流键是工具名。
 * 这些约束若只写在 javadoc 里，review 无法逐条核验；
 * 写成断言后，改动契约的人会立刻被测试挡住。
 */
class McpContractTest {

    @Test
    @DisplayName("传输方式的取值集合与 schema 枚举逐字一致（配了不存在的传输方式会在装配期落空）")
    void transportValuesMustMatchTheSchemaEnums() {
        // schema 的枚举取值来自 McpTransport —— 这里守的是「枚举自身不漂移」。
        assertThat(McpTransport.legalValues())
                .containsExactlyInAnyOrder("STREAMABLE_HTTP", "SSE", "STDIO");
        assertThat(McpTransport.parse("streamable_http")).isEqualTo(McpTransport.STREAMABLE_HTTP);
        assertThat(McpTransport.parse("  sse ")).isEqualTo(McpTransport.SSE);
        assertThatThrownBy(() -> McpTransport.parse("WEBSOCKET"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("合法取值");
        assertThatThrownBy(() -> McpTransport.parse("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("只有 STDIO 是进程内形态（决定声明时给命令还是给地址）")
    void stdioIsTheOnlyProcessLocalTransport() {
        assertThat(McpTransport.STDIO.processLocal()).isTrue();
        assertThat(McpTransport.SSE.processLocal()).isFalse();
        assertThat(McpTransport.STREAMABLE_HTTP.processLocal()).isFalse();
    }

    @Test
    @DisplayName("服务器声明缺少名称或地址时立即拒绝（错误可定位）")
    void serverSpecRejectsIncompleteDeclarations() {
        assertThatThrownBy(() -> new McpServerSpec(
                " ", "http://x", McpTransport.STREAMABLE_HTTP, true, "", Map.of(), Map.of(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("服务器名称");
        assertThatThrownBy(() -> new McpServerSpec(
                "s", "", McpTransport.STREAMABLE_HTTP, true, "", Map.of(), Map.of(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("服务器地址");
        assertThatThrownBy(() -> new McpServerSpec(
                "s", "", McpTransport.STDIO, true, "", Map.of(), Map.of(), null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("启动命令");
    }

    @Test
    @DisplayName("工具描述同时承载原名与带前缀的调用名（两者不得混为一谈）")
    void toolDescriptorKeepsOriginalAndQualifiedNamesApart() {
        McpToolDescriptor descriptor = new McpToolDescriptor(
                "srv/search", "search", "搜索", "acme_search", "acme");

        assertThat(descriptor.name()).isEqualTo("search");
        assertThat(descriptor.qualifiedName()).isEqualTo("acme_search");
        assertThat(descriptor.invocationName()).isEqualTo("acme_search");
        assertThat(descriptor.serverName()).isEqualTo("acme");
        assertThatThrownBy(() -> new McpToolDescriptor("id", " ", "d", "q", "s"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new McpToolDescriptor("id", "n", "d", " ", "s"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("逐工具策略优先于默认策略（与 permission 能力同一套语义）")
    void perToolPolicyWinsOverDefaultPolicy() {
        McpToolPolicy policy = new McpToolPolicy(
                PermissionPolicy.ALLOW,
                Map.of("denied_tool", PermissionPolicy.DENY));

        assertThat(policy.policyFor("denied_tool")).isEqualTo(PermissionPolicy.DENY);
        assertThat(policy.policyFor("other_tool")).isEqualTo(PermissionPolicy.ALLOW);
        assertThatThrownBy(() -> new McpToolPolicy(null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("审计记录承载调用主体、工具名、参数摘要、结果状态与时间（五个字段缺一不可）")
    void auditRecordCarriesAllRequiredFields() {
        Instant now = Instant.now();
        McpAuditRecord record = new McpAuditRecord(
                "tenant-a", "acme_search", "{q=abc}", McpCallStatus.SUCCESS, now);

        assertThat(record.subject()).isEqualTo("tenant-a");
        assertThat(record.toolName()).isEqualTo("acme_search");
        assertThat(record.parameterSummary()).isEqualTo("{q=abc}");
        assertThat(record.resultStatus()).isEqualTo(McpCallStatus.SUCCESS);
        assertThat(record.occurredAt()).isEqualTo(now);
        assertThat(record.successful()).isTrue();

        assertThatThrownBy(() -> new McpAuditRecord(
                " ", "t", "s", McpCallStatus.SUCCESS, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new McpAuditRecord(
                "s", " ", "s", McpCallStatus.SUCCESS, now))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new McpAuditRecord(
                "s", "t", "s", null, now))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("审计可按工具名与时间检索，且结果按时间升序")
    void auditSinkSupportsRetrievalByToolNameAndTime() {
        InMemoryMcpAuditSink sink = new InMemoryMcpAuditSink();
        Instant base = Instant.parse("2026-01-01T00:00:00Z");

        sink.record(new McpAuditRecord("s", "tool_a", "{}", McpCallStatus.SUCCESS, base));
        sink.record(new McpAuditRecord("s", "tool_b", "{}", McpCallStatus.SUCCESS, base.plusSeconds(10)));
        sink.record(new McpAuditRecord("s", "tool_a", "{}", McpCallStatus.RATE_LIMITED, base.plusSeconds(20)));

        List<McpAuditRecord> byTool = sink.query("tool_a", null, null);
        assertThat(byTool).hasSize(2);
        assertThat(byTool.get(0).occurredAt()).isBefore(byTool.get(1).occurredAt());

        List<McpAuditRecord> byWindow = sink.query(null, base.plusSeconds(5), base.plusSeconds(15));
        assertThat(byWindow).hasSize(1);
        assertThat(byWindow.get(0).toolName()).isEqualTo("tool_b");

        assertThat(sink.query("nonexistent", null, null)).isEmpty();
        assertThat(sink.all()).hasSize(3);
    }

    @Test
    @DisplayName("限流按工具维度计数：一个工具超限不影响其他工具")
    void rateLimitIsPerTool() {
        SlidingWindowMcpRateLimiter limiter = new SlidingWindowMcpRateLimiter(
                2, Duration.ofMinutes(1), Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThat(limiter.tryAcquire("tool_a")).isTrue();
        assertThat(limiter.tryAcquire("tool_a")).isTrue();
        assertThat(limiter.tryAcquire("tool_a")).isFalse();

        // 另一个工具不受影响。
        assertThat(limiter.tryAcquire("tool_b")).isTrue();
        assertThat(limiter.tryAcquire("tool_b")).isTrue();
        assertThat(limiter.tryAcquire("tool_b")).isFalse();
    }

    @Test
    @DisplayName("被拒绝的调用不占用配额（连续被拒不应让恢复时间超出窗口）")
    void rejectedCallsDoNotConsumeQuota() {
        SlidingWindowMcpRateLimiter limiter = new SlidingWindowMcpRateLimiter(
                1, Duration.ofMinutes(1), Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        assertThat(limiter.tryAcquire("tool_a")).isTrue();
        assertThat(limiter.tryAcquire("tool_a")).isFalse();
        assertThat(limiter.tryAcquire("tool_a")).isFalse();
        assertThat(limiter.currentCount("tool_a")).isEqualTo(1);
    }

    @Test
    @DisplayName("窗口滑出后配额恢复")
    void quotaRecoversAfterWindowSlides() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        SlidingWindowMcpRateLimiter limiter = new SlidingWindowMcpRateLimiter(
                1, Duration.ofSeconds(60), clock);

        assertThat(limiter.tryAcquire("tool_a")).isTrue();
        assertThat(limiter.tryAcquire("tool_a")).isFalse();

        clock.advance(Duration.ofSeconds(61));
        assertThat(limiter.tryAcquire("tool_a")).isTrue();
    }

    @Test
    @DisplayName("未配置限流时不限流（上限为整型最大值）")
    void unlimitedLimiterNeverRejects() {
        SlidingWindowMcpRateLimiter limiter = new SlidingWindowMcpRateLimiter(0);

        assertThat(limiter.limit()).isEqualTo(SlidingWindowMcpRateLimiter.UNLIMITED);
        for (int index = 0; index < 100; index++) {
            assertThat(limiter.tryAcquire("tool_a")).isTrue();
        }
    }

    @Test
    @DisplayName("服务端工具的参数定义必须存在且可读出参数名")
    void serverToolDefinitionRequiresParameters() {
        Map<String, Object> parameters = Map.of(
                "type", "object",
                "properties", Map.of("query", Map.of("type", "string")));

        McpServerToolDefinition definition =
                new McpServerToolDefinition("search", "搜索", parameters);

        assertThat(definition.parameterNames()).containsExactly("query");
        assertThat(definition.parameterView()).containsKey("type");

        assertThatThrownBy(() -> new McpServerToolDefinition("search", "d", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("参数定义");
        assertThatThrownBy(() -> new McpServerToolDefinition(" ", "d", parameters))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 可推进的测试时钟。
     */
    private static final class MutableClock extends Clock {

        /** 当前时刻。 */
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration amount) {
            this.now = this.now.plus(amount);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
