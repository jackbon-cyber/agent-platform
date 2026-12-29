package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryInboundEventStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryTurnLeaseStore;
import io.github.itaudio.agentplatform.adapter.alwayson.memory.InMemoryUserDeliveryStore;
import io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryApprovalStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionStore;
import io.github.itaudio.agentplatform.adapter.execution.memory.InMemoryExecutionUnitAdapter;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAuditEventStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.EvalDataset;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort.EvalSample;
import io.github.itaudio.agentplatform.spi.execution.ToolCallRecord;
import io.github.itaudio.agentplatform.spi.execution.ToolCallStatus;
import io.github.itaudio.agentplatform.spi.inbound.InboundEvent;
import io.github.itaudio.agentplatform.spi.inbound.InboundEventSourceTrust;
import io.github.itaudio.agentplatform.spi.inbound.TurnLease;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P2-2 Eval 飞轮：失败沉淀 Eval 样本、模型/提示词版本归因与文件数据集往返。
 */
class EvalFlywheelTest {

    /** 固定时刻。 */
    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    /** 租户。 */
    private static final String TENANT = "ten-eval";

    @Test
    @DisplayName("happy path：失败工具调用沉淀为带模型与提示词版本归因的 Eval 样本")
    void failedCallIsRecordedAsVersionedEvalSample() {
        Fixture fixture = new Fixture();
        InboundEvent event = fixture.event("evt-fail", "sess-eval");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();

        AlwaysOnMainChainService.ToolExecutionOutcome outcome = fixture.service.invokeToolWithEval(
                event, lease.leaseId(), "step-fail", "order:query", "read",
                "{\"password\":\"hunter2\",\"orderId\":\"42\"}",
                "grok-3.1", "prompt-v12", args -> {
                    throw new IllegalStateException("上游超时");
                });

        assertThat(outcome.modelVersionId()).isEqualTo("grok-3.1");
        assertThat(outcome.promptVersionId()).isEqualTo("prompt-v12");
        assertThat(outcome.trace().promptVersionIds()).containsExactly("prompt-v12");
        assertThat(outcome.trace().hasFailure()).isTrue();

        EvalDataset dataset = fixture.dataset.load("v1").orElseThrow();
        assertThat(dataset.sampleList()).hasSize(1);
        EvalSample sample = dataset.sampleList().get(0);
        assertThat(sample.input()).doesNotContain("hunter2");
        assertThat(sample.metadata())
                .containsEntry(EvalSampleSink.MODEL_VERSION_KEY, "grok-3.1")
                .containsEntry(EvalSampleSink.PROMPT_VERSION_KEY, "prompt-v12")
                .containsEntry(EvalSampleSink.STATUS_KEY, ToolCallStatus.FAILED.name());
    }

    @Test
    @DisplayName("failure path：审批未放行的调用不产生 Eval 样本，超时也不沉淀")
    void unapprovedAndUnknownCallsDoNotBecomeSamples() {
        Fixture fixture = new Fixture();
        InboundEvent event = fixture.event("evt-blocked", "sess-eval");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();

        AlwaysOnMainChainService.ToolExecutionOutcome blocked = fixture.service.invokeToolWithEval(
                event, lease.leaseId(), "step-blocked", "shell:execute", "execute",
                "{\"command\":\"rm -rf /tmp\"}", "grok-3.1", "prompt-v12",
                args -> "unreachable");

        assertThat(blocked.record().status()).isEqualTo(ToolCallStatus.RUNNING);
        // 审批未放行时不写数据集；无失败样本时也不产生新版本。
        assertThat(fixture.dataset.load("v1").orElseThrow().sampleList()).isEmpty();

        ToolCallRecord timeout = new ToolCallRecord(
                "rec-timeout", TENANT, "sess-eval", "ins-x", "step-timeout", "tool-x",
                1, "{}", null, ToolCallStatus.TIMEOUT, null, 0L, NOW, NOW);
        assertThat(EvalSampleSink.recordFailures(
                fixture.dataset, null, List.of(timeout), "grok-3.1", "prompt-v12")).isEmpty();
    }

    @Test
    @DisplayName("重复失败保留首次归因，后续版本不覆盖")
    void firstAttributionIsPreserved() {
        Fixture fixture = new Fixture();
        InboundEvent event = fixture.event("evt-repeat", "sess-eval");
        TurnLease lease = fixture.service.handleEvent(event).lease().orElseThrow();

        fixture.service.invokeToolWithEval(event, lease.leaseId(), "step-repeat",
                "order:query", "read", "{}", "grok-3.0", "prompt-v10", args -> {
                    throw new IllegalStateException("boom");
                });
        fixture.service.invokeToolWithEval(event, lease.leaseId(), "step-repeat",
                "order:query", "read", "{}", "grok-3.1", "prompt-v11", args -> {
                    throw new IllegalStateException("boom again");
                });

        EvalDataset dataset = fixture.dataset.load("v1").orElseThrow();
        assertThat(dataset.sampleList()).hasSize(1);
        assertThat(dataset.sampleList().get(0).metadata())
                .containsEntry(EvalSampleSink.MODEL_VERSION_KEY, "grok-3.0")
                .containsEntry(EvalSampleSink.PROMPT_VERSION_KEY, "prompt-v10");
    }

    @Test
    @DisplayName("文件数据集往返：写入失败样本后可读回版本归因")
    void fileDatasetRoundTrip(@TempDir Path tempDir) {
        io.github.itaudio.agentplatform.adapter.eval.file.FileEvalDatasetAdapter adapter =
                new io.github.itaudio.agentplatform.adapter.eval.file.FileEvalDatasetAdapter(tempDir);
        ToolCallRecord failed = new ToolCallRecord(
                "rec-1", TENANT, "sess-eval", "ins-1", "step-1", "order:query",
                1, "{\"password\":\"hunter2\"}", "{\"error\":\"boom\"}",
                ToolCallStatus.FAILED, null, 0L, NOW, NOW);

        EvalSampleSink.recordFailures(adapter, "v2", List.of(failed), "grok-3.1", "prompt-v12");

        assertThat(adapter.versions()).contains("v2");
        EvalDataset reloaded = adapter.load("v2").orElseThrow();
        assertThat(reloaded.sampleList()).hasSize(1);
        assertThat(reloaded.sampleList().get(0).input()).doesNotContain("hunter2");
        assertThat(reloaded.sampleList().get(0).metadata())
                .containsEntry(EvalSampleSink.MODEL_VERSION_KEY, "grok-3.1")
                .containsEntry(EvalSampleSink.PROMPT_VERSION_KEY, "prompt-v12");
    }

    @Test
    @DisplayName("failure path：空参数被拒绝")
    void nullArgumentsAreRejected() {
        assertThatThrownBy(() -> EvalSampleSink.recordFailures(null, null, List.of(), "m", "p"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EvalSampleSink.recordFailures(
                new LocalEvalDatasetAdapter(), null, null, "m", "p"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 测试夹具。 */
    private static final class Fixture {

        private final LocalEvalDatasetAdapter dataset = new LocalEvalDatasetAdapter();
        private final AlwaysOnMainChainService service;

        private Fixture() {
            // 新建 v1 作为失败沉淀目标；不把生产失败样本混进内置降级数据集。
            dataset.install(new EvalDataset("v1", List.of()));
            dataset.activate("v1");
            Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
            InMemoryExecutionUnitAdapter executionUnit = new InMemoryExecutionUnitAdapter(
                    new InMemoryExecutionStore(TENANT));
            ApprovalService approvalService = new ApprovalService(
                    new InMemoryApprovalStore(TENANT),
                    new AuditService(new InMemoryAuditEventStore(
                            new io.github.itaudio.agentplatform.runtime.tenant.TenantFilter(
                                    () -> TENANT)),
                            new io.github.itaudio.agentplatform.runtime.tenant.TenantFilter(
                                    () -> TENANT),
                            clock),
                    clock);
            EvalDatasetPort datasetPort = dataset;
            service = new AlwaysOnMainChainService(
                    new InMemoryInboundEventStore(), new InMemoryTurnLeaseStore(),
                    new InMemoryUserDeliveryStore(), executionUnit, approvalService, clock,
                    null, datasetPort);
        }

        private InboundEvent event(String eventId, String sessionId) {
            return new InboundEvent(eventId, TENANT, "web", eventId, sessionId,
                    InboundEventSourceTrust.USER_DIRECT, "{\"text\":\"目标\"}", NOW);
        }
    }
}
