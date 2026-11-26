package io.github.itaudio.agentplatform.core.capability.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditRecord;
import io.github.itaudio.agentplatform.spi.mcp.McpAuditSink;
import io.github.itaudio.agentplatform.spi.mcp.McpCallStatus;
import io.github.itaudio.agentplatform.spi.mcp.McpClient;
import io.github.itaudio.agentplatform.spi.mcp.McpRateLimiter;
import io.github.itaudio.agentplatform.spi.mcp.McpServerSpec;
import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolPolicy;
import io.github.itaudio.agentplatform.spi.mcp.McpToolResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * MCP 工具参数摘要的脱敏守护 —— Minor 9。
 *
 * <p><b>问题背景</b>：{@link McpToolGateway} 的参数摘要只做「截断到 64 字符」，
 * <b>不按键名脱敏</b> —— 密文能进摘要。
 * 安全性此前依赖下游 {@code AuditService.sanitize()} 在入库前处理，
 * 但那只是<b>巧合式覆盖</b>：嵌入式路径（{@code GovernanceAuditStoreRecorder}）
 * <b>不脱敏</b>，凭据会原样落审计。
 *
 * <p>本测试把脱敏钉在 {@code summarize()} 这条<b>第一道</b>出口上：
 * 下游脱敏保留为第二道闸，但第一道闸必须自己就能挡住敏感键。
 */
class McpToolGatewayRedactionTest {

    /** 一段真实的凭据明文。 */
    private static final String PLAINTEXT_API_KEY = "sk-live-9f8a7b6c5d4e3f2a1b0c";

    @Test
    @DisplayName("Minor 9 MCP 工具入参含 apiKey 时，参数摘要不得含明文")
    void theParameterSummaryMasksSensitiveArgumentValues() {
        RecordingAuditSink sink = new RecordingAuditSink();
        McpToolGateway gateway = gatewayFor(sink);

        gateway.invoke("acme:search", Map.of("apiKey", PLAINTEXT_API_KEY, "q", "hello"));

        assertThat(sink.records)
                .as("真实调用必须产出审计记录")
                .hasSize(1);
        String summary = sink.records.get(0).parameterSummary();
        assertThat(summary)
                .as("敏感键的取值必须在摘要里就被脱敏 —— 不能依赖下游兜底")
                .doesNotContain(PLAINTEXT_API_KEY);
        assertThat(summary)
                .as("脱敏后应保留掩码，便于判断「这里原本有凭据」")
                .contains("***");
        assertThat(summary)
                .as("非敏感键的取值保留 —— 摘要仍要能说明「调了什么」")
                .contains("hello");
    }

    @Test
    @DisplayName("Minor 9 多个敏感键形���都要脱敏")
    void everySensitiveArgumentKeyIsMasked() {
        RecordingAuditSink sink = new RecordingAuditSink();
        McpToolGateway gateway = gatewayFor(sink);

        gateway.invoke("acme:search", Map.of(
                "apiKey", PLAINTEXT_API_KEY,
                "password", "hunter2-hunter2",
                "accessToken", "at-at-at-at-atat"));

        String summary = sink.records.get(0).parameterSummary();
        assertThat(summary)
                .as("全部敏感键的取值都要脱敏")
                .doesNotContain(PLAINTEXT_API_KEY)
                .doesNotContain("hunter2-hunter2")
                .doesNotContain("at-at-at-at-atat");
    }

    @Test
    @DisplayName("Minor 9 权限拒绝路径的摘要同样要脱敏")
    void theDeniedPathAlsoMasksSensitiveArguments() {
        RecordingAuditSink sink = new RecordingAuditSink();
        McpToolGateway gateway = gatewayFor(sink, PermissionPolicy.DENY);

        gateway.invoke("acme:search", Map.of("apiKey", PLAINTEXT_API_KEY));

        assertThat(sink.records)
                .as("被拒绝的调用同样要留痕")
                .hasSize(1);
        assertThat(sink.records.get(0).parameterSummary())
                .as("拒绝路径的摘要同样不得含明文")
                .doesNotContain(PLAINTEXT_API_KEY);
    }

    /**
     * 构造调用网关。
     *
     * @param sink 审计出口
     * @return 调用网关
     */
    private McpToolGateway gatewayFor(McpAuditSink sink) {
        return gatewayFor(sink, PermissionPolicy.ALLOW);
    }

    /**
     * 构造调用网关。
     *
     * @param sink   审计出口
     * @param policy 工具权限策略
     * @return 调用网关
     */
    private McpToolGateway gatewayFor(McpAuditSink sink, PermissionPolicy policy) {
        String qualifiedName = "acme:search";
        McpToolGateway gateway = new McpToolGateway(
                Map.of("acme", new StubMcpClient()),
                new McpToolPolicy(policy, Map.of(qualifiedName, policy)),
                new UnlimitedRateLimiter(),
                sink,
                "runtime-actor");
        gateway.register(new McpToolDescriptor(
                "tool-search", "search", "测试工具", qualifiedName, "acme"));
        return gateway;
    }

    /**
     * 记录审计事件的出口替身。
     */
    private static final class RecordingAuditSink implements McpAuditSink {

        /** 记录到的审计事件。 */
        private final List<McpAuditRecord> records = new ArrayList<>();

        @Override
        public void record(McpAuditRecord record) {
            records.add(record);
        }

        @Override
        public List<McpAuditRecord> query(String toolName, Instant from, Instant to) {
            return List.copyOf(records);
        }
    }

    /**
     * 恒不限流的限流器替身。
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

    /**
     * MCP 客户端替身 —— 只回答「调用成功」。
     */
    private static final class StubMcpClient implements McpClient {

        @Override
        public String serverName() {
            return "stub";
        }

        @Override
        public void connect(McpServerSpec spec) {
            // 替身无需真实连接。
        }

        @Override
        public List<McpToolDescriptor> listTools() {
            return List.of();
        }

        @Override
        public McpToolResult invoke(String qualifiedName, Map<String, Object> arguments) {
            return McpToolResult.success("ok", qualifiedName);
        }

        @Override
        public void close() {
            // 替身无需真实关闭。
        }
    }
}
