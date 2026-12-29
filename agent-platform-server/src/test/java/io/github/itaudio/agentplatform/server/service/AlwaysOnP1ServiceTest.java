package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryUserDeliveryStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.core.capability.sandbox.SandboxCapability;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.inbound.HelperOffloadResult;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionRequest;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutionResult;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentExecutorPort;
import io.github.itaudio.agentplatform.spi.orchestration.SubAgentTaskHandle;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 常驻 Agent P1：沙箱工具调用与 Helper 上下文卸载测试。
 */
class AlwaysOnP1ServiceTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    /** 租户。 */
    private static final String TENANT = "ten-p1";

    @Test
    @DisplayName("happy path：只读沙箱命令经主链路执行并回写调用流水")
    void readOnlySandboxCommandRunsUnderActiveLease() {
        Fixture fixture = new Fixture(new RecordingBackend());
        InboundEvent event = fixture.event("evt-read", "sess-read");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();

        AlwaysOnMainChainService.ToolExecutionOutcome outcome = fixture.service.invokeSandboxTool(
                event, lease.leaseId(), "step-read", "{\"command\":\"cat /tmp/report.txt\"}");

        assertThat(outcome.record().status()).as("输出=%s", outcome.output())
                .isEqualTo(ToolCallStatus.SUCCESS);
        assertThat(outcome.output()).contains("exitCode").contains("0");
        assertThat(fixture.backend.commands).as("输出=%s", outcome.output())
                .containsExactly("cat /tmp/report.txt");
        assertThat(fixture.backend.keys).containsExactly(
                new SandboxIsolationKey("sess-read", "desktop"));
    }

    @Test
    @DisplayName("failure path：写命令在审批前 Fail-Closed 阻塞，已批准后才执行")
    void writeSandboxCommandRequiresApproval() {
        Fixture fixture = new Fixture(new RecordingBackend());
        InboundEvent event = fixture.event("evt-write", "sess-write");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();
        String args = "{\"command\":\"rm -rf /tmp/work\"}";

        AlwaysOnMainChainService.ToolExecutionOutcome blocked = fixture.service.invokeSandboxTool(
                event, lease.leaseId(), "step-write", args);
        assertThat(blocked.record().status()).isEqualTo(ToolCallStatus.RUNNING);
        assertThat(fixture.backend.commands).isEmpty();

        String approvalId = "apr-" + event.eventId() + "-" + blocked.record().recordId();
        fixture.approvalService.approve(approvalId, "alice", "同意");
        AlwaysOnMainChainService.ToolExecutionOutcome approved = fixture.service.invokeSandboxTool(
                event, lease.leaseId(), "step-write", args);
        assertThat(approved.output()).contains("exitCode");
        assertThat(fixture.backend.commands).as("输出=%s", approved.output())
                .containsExactly("rm -rf /tmp/work");
    }

    @Test
    @DisplayName("failure path：链式命令即使以只读命令开头也按有副作用处理")
    void chainedCommandIsNotTreatedAsReadOnly() {
        Fixture fixture = new Fixture(new RecordingBackend());
        InboundEvent event = fixture.event("evt-chain", "sess-chain");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();

        AlwaysOnMainChainService.ToolExecutionOutcome outcome = fixture.service.invokeSandboxTool(
                event, lease.leaseId(), "step-chain", "{\"command\":\"cat /tmp/a && rm /tmp/b\"}");

        assertThat(fixture.backend.commands).isEmpty();
        assertThat(outcome.record().status()).isEqualTo(ToolCallStatus.RUNNING);
    }

    @Test
    @DisplayName("happy path：Helper 大输出外置到沙箱文件，主上下文只留简短结论与路径")
    void helperOutputIsOffloadedToSandboxFile() {
        Fixture fixture = new Fixture(new RecordingBackend());
        SandboxCapability capability = fixture.sandboxCapability();
        capability.createSandbox("sess-helper", "desktop", "alpine:3.20");
        String longOutput = "审阅完成：发现 3 处需要修改\n" + "x".repeat(2000);

        HelperContextOffloader offloader = new HelperContextOffloader(
                new StubExecutor(SubAgentExecutionResult.completed("task-1", longOutput)));
        HelperOffloadResult result = offloader.offloadToSandbox(
                "code-helper", "审阅代码", Map.of(), Duration.ofSeconds(10),
                capability, "sess-helper", "desktop");

        assertThat(result.summary()).isEqualTo("审阅完成：发现 3 处需要修改");
        assertThat(result.payloadRefs()).containsKey("task-1");
        assertThat(result.mainContextText()).doesNotContain("x".repeat(2000));
        assertThat(fixture.backend.commands).anyMatch(command -> command.contains("/helper-output/"));
    }

    @Test
    @DisplayName("failure path：Helper 超时后取消任务，主上下文只收到超时提示")
    void helperTimeoutCancelsTask() {
        AtomicInteger cancellations = new AtomicInteger();
        HelperContextOffloader offloader = new HelperContextOffloader(new StubExecutor(
                SubAgentExecutionResult.timedOut("task-2")) {
            @Override
            public boolean cancel(String taskId) {
                cancellations.incrementAndGet();
                return true;
            }
        });

        HelperOffloadResult result = offloader.offload(
                "browser-helper", "抓取网页", Map.of(), Duration.ofSeconds(1),
                (output, taskId) -> "unused");

        assertThat(result.timedOut()).isTrue();
        assertThat(result.payloadRefs()).isEmpty();
        assertThat(cancellations.get()).isEqualTo(1);
    }

    /** 主链路测试夹具。 */
    private static final class Fixture {

        /** 记录命令的测试后端。 */
        private final RecordingBackend backend;
        private final AlwaysOnMainChainService service;
        private final ApprovalService approvalService;
        private final SandboxCapability sandbox;

        private Fixture(RecordingBackend backend) {
            TenantFilter tenantFilter = new TenantFilter(() -> TENANT);
            this.backend = backend;
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            InMemoryExecutionUnitAdapter executionUnit = new InMemoryExecutionUnitAdapter(
                    new InMemoryExecutionStore(TENANT));
            approvalService = new ApprovalService(
                    new InMemoryApprovalStore(TENANT),
                    new AuditService(new InMemoryAuditEventStore(tenantFilter), tenantFilter, clock),
                    clock);
            sandbox = new SandboxCapability(backend, clock);
            assembleSandbox(sandbox);
            service = new AlwaysOnMainChainService(
                    new InMemoryInboundEventStore(), new InMemoryTurnLeaseStore(),
                    new InMemoryUserDeliveryStore(), executionUnit, approvalService, clock, sandbox);
        }

        /** 按定义装配沙箱能力 —— 与生产装配路径同一语义。 */
        private void assembleSandbox(SandboxCapability capability) {
            AgentSpec spec = new AgentSpec("1.0", "always-on", null, null, "prompt",
                    List.of(new CapabilitySpec("sandbox",
                            Map.of("imageWhitelist", List.of("alpine:3.20")))),
                    List.of());
            DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            registry.register(capability);
            CapabilityAssembly assembly = registry.assemble(spec, new CapabilityContext() {
                @Override
                public AgentSpec spec() {
                    return spec;
                }

                @Override
                public String tenantId() {
                    return TENANT;
                }

                @Override
                public CapabilityAudit audit() {
                    return (action, detail) -> {
                    };
                }

                @Override
                public AssemblySnapshotStore snapshotStore() {
                    return AssemblySnapshotStore.noop();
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
            });
            HarnessAgentFacade.create((AgentBuilder) assembly.builder());
        }

        private SandboxCapability sandboxCapability() {
            return sandbox;
        }

        private InboundEvent event(String eventId, String sessionId) {
            return new InboundEvent(eventId, TENANT, "web", eventId, sessionId,
                    InboundEventSourceTrust.USER_DIRECT, "{\"text\":\"目标\"}", NOW);
        }
    }

    /** 记录命令的测试沙箱后端。 */
    private static final class RecordingBackend implements SandboxBackend {

        private final List<String> commands = new ArrayList<>();
        private final List<SandboxIsolationKey> keys = new ArrayList<>();

        @Override
        public String id() {
            return "p1-recording";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public SandboxInstance create(
                SandboxIsolationKey key, String image, SandboxPolicy policy) {
            return new SandboxInstance(key, image, id());
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            commands.add(command);
            keys.add(key);
            return new SandboxExecution(0, "ok", false);
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
        }

        @Override
        public List<String> listFiles(SandboxIsolationKey key) {
            return List.of();
        }

        @Override
        public byte[] readFile(SandboxIsolationKey key, String filePath) {
            return new byte[0];
        }

        @Override
        public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
        }
    }

    /** 返回固定结果的 Helper 执行端口。 */
    private static class StubExecutor implements SubAgentExecutorPort {

        private final SubAgentExecutionResult result;

        StubExecutor(SubAgentExecutionResult result) {
            this.result = result;
        }

        @Override
        public String id() {
            return "stub-helper";
        }

        @Override
        public SubAgentTaskHandle dispatch(SubAgentExecutionRequest request) {
            return new SubAgentTaskHandle(result.taskId(), request.subAgentName());
        }

        @Override
        public SubAgentExecutionResult awaitResult(String taskId, Duration timeout) {
            return result;
        }

        @Override
        public boolean cancel(String taskId) {
            return true;
        }

        @Override
        public PortCapability capability() {
            return new PortCapability(Map.of(DEGRADED, "true"));
        }
    }
}
