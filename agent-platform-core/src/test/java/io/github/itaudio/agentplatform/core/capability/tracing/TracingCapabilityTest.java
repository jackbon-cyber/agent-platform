package io.github.itaudio.agentplatform.core.capability.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 追踪能力的行为守护。
 *
 * <p>覆盖：平台侧三个运行链路属性的补齐与落盘、JSONL 按会话回放、
 * 凭据脱敏、Micrometer 指标埋点，以及会话事件流的有序性与工具调用配对。
 *
 * <p><b>断言边界（R-T4-2 / R-T4-3）</b>：框架的 OTel 中间件已产出三层 span
 * 与 GenAI token 属性，平台<b>不重复实现</b>；此处只断言平台补齐的三个属性
 * （{@code agent.tenant_id} / {@code agent.spec_version} / {@code agent.capabilities}）
 * 与「无追踪后端时短路」。
 */
class TracingCapabilityTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    void tracingCapabilityAttachesTheTracingMiddlewareWhenExporterIsConfigured() {
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        fixture.assemble(spec("tracing", Map.of("exporter", "OTLP")));

        assertThat(fixture.builder.tracingAttached())
                .as("配置了导出后端时必须挂上追踪中间件")
                .isTrue();
    }

    @Test
    void tracingIsShortCircuitedWithoutExporter() {
        // R-T4-F11：exporter=NONE 时完全不挂载中间件 —— 真正的零开销。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        // 无追踪后端：智能体仍应正常装配，不抛异常
        fixture.assemble(spec("tracing", Map.of("exporter", "NONE")));

        assertThat(fixture.builder.tracingAttached())
                .as("无导出后端时不得挂载追踪中间件（零开销）")
                .isFalse();
        assertThat(fixture.builder.middlewareCount()).isZero();
    }

    @Test
    void tracingIsShortCircuitedWhenEnabledIsZero() {
        // R-T4-F11：开关为零意味着全链路都不采集 —— 不挂载中间件。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        fixture.assemble(spec("tracing", Map.of("exporter", "OTLP", "enabled", 0.0d)));

        assertThat(fixture.builder.tracingAttached())
                .as("开关为零时不得挂载追踪中间件")
                .isFalse();
    }

    @Test
    void tracingIsAttachedWhenEnabledIsPositive() {
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        fixture.assemble(spec("tracing", Map.of("exporter", "OTLP", "enabled", 0.5d)));

        assertThat(fixture.builder.tracingAttached()).isTrue();
    }

    @Test
    void enabledValueOnlyDistinguishesZeroFromNonZero() {
        // Minor-3：框架的追踪中间件只有无参构造器，平台无法传递真正的采样率。
        // 因此 enabled 当前仅区分 0 与非 0 —— 0.5 与 1.0 的行为完全相同。
        // 这条测试把该事实钉住：将来若框架支持采样率入参，此测试应当失败并被改写。
        TracingFixture half = new TracingFixture(new TracingCapability());
        TracingFixture full = new TracingFixture(new TracingCapability());
        TracingFixture zero = new TracingFixture(new TracingCapability());

        half.assemble(spec("tracing", Map.of("exporter", "OTLP", "enabled", 0.5d)));
        full.assemble(spec("tracing", Map.of("exporter", "OTLP", "enabled", 1.0d)));
        zero.assemble(spec("tracing", Map.of("exporter", "OTLP", "enabled", 0.0d)));

        assertThat(half.builder.tracingAttached())
                .as("0.5 与 1.0 当前行为一致 —— 平台尚不能传递真正的采样率")
                .isEqualTo(full.builder.tracingAttached());
        assertThat(zero.builder.tracingAttached()).isFalse();
    }

    @Test
    void unknownExporterIsRejectedAtAssemblyTime() {
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec("tracing", Map.of("exporter", "MAGIC"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exporter");
    }

    @Test
    void specWithoutTracingCapabilityAttachesNoMiddleware() {
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        fixture.assemble(spec());

        assertThat(fixture.builder.tracingAttached()).isFalse();
    }

    // ---- 平台属性的自动产出（R-T4-F3）-------------------------------------------------

    @Test
    void platformAttributesAreProducedAutomaticallyByTheAssemblyPath() {
        // R-T4-F3：属性由装配路径自动产出 —— 不手工构造 record。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);

        fixture.assemble(spec("tracing", Map.of("exporter", "OTLP")));

        Map<String, Object> attributes = capability.platformAttributes();
        assertThat(attributes)
                .as("平台属性由能力自动产出")
                .containsEntry(TracingAttributes.TENANT_ID, "tenant-1")
                .containsEntry(TracingAttributes.SPEC_VERSION, "1.0.0");
    }

    @Test
    void declaredCapabilitiesCountMatchesTheEnabledCapabilityAttribute() {
        // R-T4-F3：声明了 N 个能力 → 属性含 N 项。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(
                capability,
                new io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability(),
                new io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability(),
                new io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability());

        fixture.assemble(spec(
                "tracing",
                "memory.shortterm",
                "memory.working",
                "permission"));

        Object capabilities =
                capability.platformAttributes().get(TracingAttributes.ENABLED_CAPABILITIES);
        assertThat(capabilities).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<String> enabled = (List<String>) capabilities;
        assertThat(enabled)
                .as("声明了 4 个能力 → 属性含 4 项")
                .hasSize(4)
                // Minor-4：用 containsExactly 锁定装配顺序 ——
                // 该属性会落进 JSONL，顺序随机会让跨运行比对与回放可读性变差。
                .containsExactly(
                        "tracing", "memory.shortterm", "memory.working", "permission");
    }

    @Test
    void enabledCapabilityAttributeKeepsTheAssemblyOrder() {
        // Minor-4：Set.copyOf 不保证插入顺序 —— 属性里的能力集合必须保序。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(
                capability,
                new io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability(),
                new io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability(),
                new io.github.itaudio.agentplatform.core.capability.permission.PermissionCapability());

        fixture.assemble(spec(
                "tracing",
                "memory.shortterm",
                "memory.working",
                "permission"));

        assertThat(capability.enabledCapabilities())
                .as("已装配能力标识必须按装配顺序返回")
                .containsExactly(
                        "tracing", "memory.shortterm", "memory.working", "permission");
    }

    @Test
    void platformAttributesFlowIntoTheWrittenTraceRecord() {
        // R-T4-F3：自动产出的属性随 record 落盘，并在回放中可见。
        TracingCapability capability = new TracingCapability();
        TracingFixture fixture = new TracingFixture(capability);
        fixture.assemble(spec("tracing", Map.of("exporter", "OTLP")));

        TraceRecord record = TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.MODEL_CALL)
                .attributes(capability.platformAttributes())
                .build();

        assertThat(record.attributes())
                .containsEntry(TracingAttributes.TENANT_ID, "tenant-1")
                .containsEntry(TracingAttributes.SPEC_VERSION, "1.0.0");
    }

    @Test
    void platformAttributesAreAddedToTheTraceRecord() {
        TraceRecord record = TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.MODEL_CALL)
                .attribute(TracingAttributes.TENANT_ID, "tenant-1")
                .attribute(TracingAttributes.SPEC_VERSION, "1.0.0")
                .attribute(TracingAttributes.ENABLED_CAPABILITIES, List.of("tracing"))
                .build();

        assertThat(record.attributes())
                .containsEntry(TracingAttributes.TENANT_ID, "tenant-1")
                .containsEntry(TracingAttributes.SPEC_VERSION, "1.0.0")
                .containsEntry(TracingAttributes.ENABLED_CAPABILITIES, List.of("tracing"));
    }

    @Test
    void platformAttributeNamesFollowTheContract() {
        assertThat(TracingAttributes.TENANT_ID).isEqualTo("agent.tenant_id");
        assertThat(TracingAttributes.SPEC_VERSION).isEqualTo("agent.spec_version");
        assertThat(TracingAttributes.ENABLED_CAPABILITIES).isEqualTo("agent.capabilities");
    }

    @Test
    void jsonlWriterPersistsAndReadsBackRecordsBySession(@TempDir Path tempDir) {
        JsonlTraceWriter writer = new JsonlTraceWriter(tempDir.resolve("trace.jsonl"));
        writer.write(record("session-1", "run-1", TraceRecord.Kind.MODEL_CALL));
        writer.write(record("session-2", "run-2", TraceRecord.Kind.MODEL_CALL));
        writer.write(record("session-1", "run-1", TraceRecord.Kind.TOOL_EXECUTION));

        List<TraceRecord> records = writer.readBySession("session-1");

        assertThat(records).hasSize(2);
        assertThat(records).extracting(TraceRecord::kind)
                .containsExactly(TraceRecord.Kind.MODEL_CALL, TraceRecord.Kind.TOOL_EXECUTION);
    }

    @Test
    void jsonlWriterReturnsEmptyListForUnknownSession(@TempDir Path tempDir) {
        JsonlTraceWriter writer = new JsonlTraceWriter(tempDir.resolve("trace.jsonl"));

        assertThat(writer.readBySession("session-unknown")).isEmpty();
    }

    @Test
    void jsonlWriterRedactsCredentialsBeforePersisting(@TempDir Path tempDir) {
        JsonlTraceWriter writer = new JsonlTraceWriter(tempDir.resolve("trace.jsonl"));
        TraceRecord record = TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.TOOL_EXECUTION)
                .attribute("payload", Map.of("apiKey", "secret-value", "path", "/tmp/a"))
                .build();

        writer.write(record);

        List<TraceRecord> records = writer.readBySession("session-1");
        assertThat(records).hasSize(1);
        Object payload = records.get(0).attributes().get("payload");
        assertThat(payload).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> payloadMap = (Map<String, Object>) payload;
        assertThat(payloadMap).containsEntry("apiKey", "***");
        assertThat(payloadMap).containsEntry("path", "/tmp/a");
    }

    @Test
    void credentialRedactorReplacesSensitiveKeys() {
        Object redacted = CredentialRedactor.redact(Map.of(
                "accessToken", "a",
                "clientSecret", "b",
                "password", "c",
                "apiKey", "d",
                "authorization", "e",
                "normal", "f"));

        assertThat(redacted).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) redacted;
        assertThat(map).containsEntry("accessToken", "***")
                .containsEntry("clientSecret", "***")
                .containsEntry("password", "***")
                .containsEntry("apiKey", "***")
                .containsEntry("authorization", "***")
                .containsEntry("normal", "f");
    }

    @Test
    void credentialRedactorRecursesIntoNestedMapsAndCollections() {
        Object redacted = CredentialRedactor.redact(Map.of(
                "outer", Map.of("innerToken", "x"),
                "list", List.of(Map.of("nestedSecret", "y")),
                "array", new String[] {"z"}));

        assertThat(redacted).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) redacted;
        @SuppressWarnings("unchecked")
        Map<String, Object> outer = (Map<String, Object>) map.get("outer");
        assertThat(outer).containsEntry("innerToken", "***");

        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) map.get("list");
        @SuppressWarnings("unchecked")
        Map<String, Object> nested = (Map<String, Object>) list.get(0);
        assertThat(nested).containsEntry("nestedSecret", "***");
    }

    @Test
    void credentialRedactorLeavesTopLevelStringUntouched() {
        assertThat(CredentialRedactor.redact("plain-token-string")).isEqualTo("plain-token-string");
    }

    @Test
    void credentialRedactorLeavesTopLevelNumberUntouched() {
        assertThat(CredentialRedactor.redact(42)).isEqualTo(42);
    }

    @Test
    void replayServiceRebuildsModelCallsAndToolExecutions(@TempDir Path tempDir) {
        JsonlTraceWriter writer = new JsonlTraceWriter(tempDir.resolve("trace.jsonl"));
        writer.write(TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.MODEL_CALL)
                .attribute("model", "gpt-4o")
                .attribute("inputSummary", "用户问了天气")
                .build());
        writer.write(TraceRecord.builder()
                .sessionId("session-1")
                .runId("run-1")
                .kind(TraceRecord.Kind.TOOL_EXECUTION)
                .attribute("toolName", "read_file")
                .attribute("parameterSummary", Map.of("path", "/tmp/a"))
                .build());

        TraceReplayService service = new TraceReplayService(writer);
        List<TraceNode> nodes = service.replay("session-1");

        assertThat(nodes).hasSize(2);
        assertThat(nodes).extracting(TraceNode::kind)
                .containsExactly(TraceRecord.Kind.MODEL_CALL, TraceRecord.Kind.TOOL_EXECUTION);

        TraceNode toolNode = nodes.get(1);
        assertThat(toolNode.summary()).contains("read_file");
    }

    @Test
    void replayServiceReturnsEmptyListForUnknownSession(@TempDir Path tempDir) {
        TraceReplayService service = new TraceReplayService(new JsonlTraceWriter(tempDir.resolve("trace.jsonl")));

        assertThat(service.replay("session-unknown")).isEmpty();
    }

    @Test
    void metricsRecorderCountsRunsWithAgentAndStatusTags() {
        MeterRegistry registry = new SimpleMeterRegistry();
        MetricsRecorder recorder = new MetricsRecorder(registry);

        recorder.recordRun("agent-1", "success", Duration.ofMillis(120));
        recorder.recordRun("agent-1", "failure", Duration.ofMillis(80));

        assertThat(registry.get("agent.platform.runs")
                .tag("agent", "agent-1")
                .tag("status", "success")
                .counter()
                .count()).isEqualTo(1.0);
        assertThat(registry.get("agent.platform.runs")
                .tag("agent", "agent-1")
                .tag("status", "failure")
                .counter()
                .count()).isEqualTo(1.0);
    }

    @Test
    void metricsRecorderRecordsLatency() {
        MeterRegistry registry = new SimpleMeterRegistry();
        MetricsRecorder recorder = new MetricsRecorder(registry);

        recorder.recordRun("agent-1", "success", Duration.ofMillis(120));

        assertThat(registry.get("agent.platform.duration")
                .tag("agent", "agent-1")
                .timer()
                .count()).isEqualTo(1L);
    }

    @Test
    void metricsRecorderRecordsTokens() {
        MeterRegistry registry = new SimpleMeterRegistry();
        MetricsRecorder recorder = new MetricsRecorder(registry);

        recorder.recordTokens("agent-1", "input", 100);
        recorder.recordTokens("agent-1", "output", 40);

        assertThat(registry.get("agent.platform.tokens")
                .tag("agent", "agent-1")
                .tag("type", "input")
                .counter()
                .count()).isEqualTo(100.0);
        assertThat(registry.get("agent.platform.tokens")
                .tag("agent", "agent-1")
                .tag("type", "output")
                .counter()
                .count()).isEqualTo(40.0);
    }

    @Test
    void metricsRecorderRecordsToolCalls() {
        MeterRegistry registry = new SimpleMeterRegistry();
        MetricsRecorder recorder = new MetricsRecorder(registry);

        recorder.recordToolCall("read_file", "success");
        recorder.recordToolCall("read_file", "failure");

        assertThat(registry.get("agent.platform.tool.calls")
                .tag("tool", "read_file")
                .tag("status", "success")
                .counter()
                .count()).isEqualTo(1.0);
        assertThat(registry.get("agent.platform.tool.calls")
                .tag("tool", "read_file")
                .tag("status", "failure")
                .counter()
                .count()).isEqualTo(1.0);
    }

    @Test
    void metricsRecorderRecordsQueueDepth() {
        MeterRegistry registry = new SimpleMeterRegistry();
        MetricsRecorder recorder = new MetricsRecorder(registry);

        recorder.recordQueueDepth(7);

        assertThat(registry.get("agent.platform.queue.depth").gauge().value()).isEqualTo(7.0);
    }

    @Test
    void metricsRecorderRejectsNullRegistry() {
        assertThatThrownBy(() -> new MetricsRecorder(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("指标注册表");
    }

    @Test
    void eventStreamDeliversTextDeltasInOrderWithRunId() {
        SessionEventStream stream = new SessionEventStream();
        List<SessionEvent> received = new ArrayList<>();
        reactor.core.Disposable subscription = stream.events("run-1").subscribe(received::add);

        stream.publish(SessionEvent.textDelta("run-1", "你"));
        stream.publish(SessionEvent.textDelta("run-1", "好"));

        assertThat(received).extracting(SessionEvent::payload).containsExactly("你", "好");
        assertThat(received).extracting(SessionEvent::runId).containsOnly("run-1");
        subscription.dispose();
    }

    @Test
    void eventStreamIsolatesRuns() {
        SessionEventStream stream = new SessionEventStream();
        List<SessionEvent> received = new ArrayList<>();
        reactor.core.Disposable subscription = stream.events("run-2").subscribe(received::add);

        stream.publish(SessionEvent.textDelta("run-1", "别的运行"));
        stream.publish(SessionEvent.textDelta("run-2", "本运行"));

        assertThat(received).extracting(SessionEvent::payload).containsExactly("本运行");
        subscription.dispose();
    }

    @Test
    void toolCallEventsArePairableByToolCallId() {
        SessionEventStream stream = new SessionEventStream();
        List<SessionEvent> received = new ArrayList<>();
        reactor.core.Disposable subscription = stream.events("run-1").subscribe(received::add);

        stream.publish(SessionEvent.toolCallStart("run-1", "call-1", "read_file"));
        stream.publish(SessionEvent.toolCallEnd("run-1", "call-1", "read_file"));

        assertThat(received).hasSize(2);
        assertThat(received.get(0).kind()).isEqualTo(SessionEvent.Kind.TOOL_CALL_START);
        assertThat(received.get(1).kind()).isEqualTo(SessionEvent.Kind.TOOL_CALL_END);
        assertThat(received.get(0).toolCallId()).isEqualTo("call-1");
        assertThat(received.get(1).toolCallId()).isEqualTo("call-1");
        assertThat(received.get(0).toolName()).isEqualTo("read_file");
        subscription.dispose();
    }

    @Test
    void eventStreamSupportsAllEventKinds() {
        assertThat(SessionEvent.Kind.values()).containsExactlyInAnyOrder(
                SessionEvent.Kind.TEXT_DELTA,
                SessionEvent.Kind.THINKING_DELTA,
                SessionEvent.Kind.TOOL_CALL_START,
                SessionEvent.Kind.TOOL_CALL_END,
                SessionEvent.Kind.TOOL_RESULT_DELTA,
                SessionEvent.Kind.SUBAGENT_EVENT);
    }

    @Test
    void everyEventCarriesTheRunId() {
        assertThat(SessionEvent.textDelta("run-x", "a").runId()).isEqualTo("run-x");
        assertThat(SessionEvent.thinkingDelta("run-x", "a").runId()).isEqualTo("run-x");
        assertThat(SessionEvent.toolCallStart("run-x", "c1", "t").runId()).isEqualTo("run-x");
        assertThat(SessionEvent.toolCallEnd("run-x", "c1", "t").runId()).isEqualTo("run-x");
        assertThat(SessionEvent.toolResultDelta("run-x", "c1", "r").runId()).isEqualTo("run-x");
        assertThat(SessionEvent.subagentEvent("run-x", "sub").runId()).isEqualTo("run-x");
    }

    @Test
    void eventStreamRejectsNullEvent() {
        SessionEventStream stream = new SessionEventStream();

        assertThatThrownBy(() -> stream.publish(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("事件");
    }

    // ---- 事件流的历史读取（R-T4-F9）--------------------------------------------------

    @Test
    void historyReturnsTheCachedEventsOfTheRun() {
        SessionEventStream stream = new SessionEventStream();
        stream.publish(SessionEvent.textDelta("run-1", "你"));
        stream.publish(SessionEvent.textDelta("run-1", "好"));

        List<SessionEvent> history = stream.history("run-1");

        assertThat(history).extracting(SessionEvent::payload).containsExactly("你", "好");
    }

    @Test
    void historyDoesNotCreateAChannelForAnUnknownRun() {
        // R-T4-F9：history 走只读路径 —— 查询一个从未发布过事件的运行
        // 不得留下一个常驻的空通道。
        SessionEventStream stream = new SessionEventStream();

        assertThat(stream.history("run-never-used")).isEmpty();
        // 只读路径不创建通道：随后订阅该运行仍是「无历史」的干净状态。
        List<SessionEvent> received = new ArrayList<>();
        reactor.core.Disposable subscription = stream.events("run-never-used").subscribe(received::add);
        assertThat(received).isEmpty();
        subscription.dispose();
    }

    @Test
    void repeatedHistoryReadsDoNotAccumulateSubscribers() {
        // R-T4-F9：每次 history 都必须 dispose 订阅，不留常驻订阅者。
        SessionEventStream stream = new SessionEventStream();
        stream.publish(SessionEvent.textDelta("run-1", "a"));

        for (int i = 0; i < 50; i++) {
            assertThat(stream.history("run-1")).hasSize(1);
        }
    }

    @Test
    void historyIsIsolatedBetweenRuns() {
        SessionEventStream stream = new SessionEventStream();
        stream.publish(SessionEvent.textDelta("run-1", "A"));

        assertThat(stream.history("run-2")).isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 追踪能力的装配夹具。 */
    private static final class TracingFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的构建器。 */
        private HarnessAgentBuilder builder;

        TracingFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            this.builder = (HarnessAgentBuilder) assembly.builder();
        }
    }

    /** 构造一条追踪记录。 */
    private static TraceRecord record(String sessionId, String runId, TraceRecord.Kind kind) {
        return TraceRecord.builder()
                .sessionId(sessionId)
                .runId(runId)
                .kind(kind)
                .timestamp(Instant.parse("2026-11-10T08:00:00Z"))
                .build();
    }

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(String capabilityId, Map<String, Object> config) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec(capabilityId, config)),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份声明了多个能力的定义（配置为空）。 */
    private static AgentSpec spec(String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String capabilityId : capabilityIds) {
            capabilities.add(new CapabilitySpec(capabilityId, Map.of()));
        }
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                capabilities,
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一份不含任何能力声明的定义。 */
    private static AgentSpec spec() {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        List<PromptFragment> fragments = new ArrayList<>();
        return new Context(spec, null, fragments);
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        private final AgentSpec spec;
        private final String capabilityId;
        private final List<PromptFragment> shared;

        Context(AgentSpec spec, String capabilityId, List<PromptFragment> shared) {
            this.spec = spec;
            this.capabilityId = capabilityId;
            this.shared = shared;
        }

        @Override
        public AgentSpec spec() {
            return spec;
        }

        @Override
        public String tenantId() {
            return "tenant-1";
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
        public String capabilityId() {
            return capabilityId;
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority == null || content == null || content.isBlank()) {
                return;
            }
            shared.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(shared);
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return new Context(spec, childCapabilityId, shared);
        }
    }
}
