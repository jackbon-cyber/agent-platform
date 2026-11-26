package io.github.itaudio.agentplatform.core.capability.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.HarnessAgentFacade;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAssembly;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spi.sandbox.ArtifactDelivery;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 沙箱能力的<b>被测对象</b>行为守护（5.8–5.12）。
 *
 * <p><b>关键约束（Task 4 的教训）</b>：断言一律经<b>能力自身</b>的入口
 * （{@link SandboxCapability#createSandbox} /
 * {@link SandboxCapability#execute} /
 * {@link SandboxCapability#deliverArtifact} /
 * {@link SandboxCapability#reclaim}），
 * <b>不</b>绕到后端实现去测 —— 否则测的是邻居，不是能力。
 */
class SandboxCapabilityTest {

    /** 允许的镜像。 */
    private static final String ALLOWED_IMAGE = "registry.example.com/team/app:1.0";

    /** 白名单外的镜像。 */
    private static final String DENIED_IMAGE = "evil.example.com/backdoor:latest";

    /** 可推进的固定时钟 —— 空闲回收的时间断言依赖它。 */
    private static final AdjustableClock FIXED_CLOCK =
            new AdjustableClock(Instant.parse("2026-11-10T00:00:00Z"));

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 5.9 镜像白名单 --------------------------------------------------------------

    @Test
    @DisplayName("5.9 白名单外的镜像创建被拒绝，且不创建任何实例")
    void imageOutsideWhitelistIsRejectedAndNoInstanceIsCreated() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));

        assertThatThrownBy(() -> capability.createSandbox("session-1", "sandbox-1", DENIED_IMAGE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(DENIED_IMAGE)
                .hasMessageContaining("白名单");

        assertThat(backend.createdCount())
                .as("白名单外的镜像不得创建任何沙箱实例")
                .isZero();
        assertThat(capability.instances())
                .as("被拒绝后不得留下实例残留")
                .isEmpty();
    }

    @Test
    @DisplayName("5.9 白名单内的镜像可以创建沙箱")
    void imageInsideWhitelistIsAccepted() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));

        SandboxInstance instance = capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        assertThat(instance).isNotNull();
        assertThat(instance.image()).isEqualTo(ALLOWED_IMAGE);
        assertThat(backend.createdCount()).isEqualTo(1);
    }

    // ---- 5.8 资源限制与超时 -----------------------------------------------------------

    @Test
    @DisplayName("5.8 创建沙箱时资源限制真实传给后端")
    void resourceLimitsArePassedToTheBackend() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "cpuLimit", 2.0d,
                "memoryLimitMb", 1024,
                "ephemeralStorageMb", 2048,
                "timeoutSeconds", 45)));

        capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        SandboxPolicy passed = backend.lastPolicy();
        assertThat(passed).isNotNull();
        assertThat(passed.cpuLimit()).isEqualTo(2.0d);
        assertThat(passed.memoryLimitMb()).isEqualTo(1024);
        assertThat(passed.ephemeralStorageMb()).isEqualTo(2048);
        assertThat(passed.timeoutSeconds()).isEqualTo(45);
    }

    @Test
    @DisplayName("5.8 执行超时后执行被终止且沙箱被回收")
    void timedOutExecutionIsTerminatedAndSandboxIsReclaimed() {
        RecordingBackend backend = new RecordingBackend();
        backend.executionResult.set(new SandboxExecution(124, "超时", true));
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));
        capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        SandboxExecution execution = capability.execute(
                "session-1", "sandbox-1", "sleep 100", "exec-1");

        assertThat(execution.timedOut())
                .as("超时的执行必须被标记为已终止")
                .isTrue();
        assertThat(backend.destroyedCount())
                .as("超时后沙箱资源必须被回收")
                .isEqualTo(1);
        assertThat(capability.instances())
                .as("回收后不得残留实例")
                .isEmpty();
    }

    // ---- 5.10 租约与并发互斥 ----------------------------------------------------------

    @Test
    @DisplayName("5.10 后到请求按 REJECT 策略收到占用提示，不并发操作同一沙箱")
    void laterRequestGetsOccupiedSignalUnderRejectPolicy() {
        RecordingBackend backend = new RecordingBackend();
        backend.executionHook.set(() -> {
            // 第一个执行持有租约期间，第二个请求到达。
            SandboxCapability capability = backend.capabilityRef.get();
            SandboxExecution second = capability.execute(
                    "session-1", "sandbox-1", "echo second", "exec-2");
            backend.secondExecution.set(second);
            return new SandboxExecution(0, "ok", false);
        });
        SandboxCapability capability = new SandboxCapability(backend);
        backend.capabilityRef.set(capability);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "leaseWaitPolicy", "REJECT")));
        capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        capability.execute("session-1", "sandbox-1", "echo first", "exec-1");

        SandboxExecution second = backend.secondExecution.get();
        assertThat(second).as("第二个请求必须拿到执行结果").isNotNull();
        assertThat(second.exitCode())
                .as("被占用时不得并发执行 —— 必须返回占用状态")
                .isNotZero();
        assertThat(second.output())
                .as("占用提示必须指明沙箱被占用")
                .contains("占用");
    }

    @Test
    @DisplayName("5.10 同一沙箱不被并发操作 —— 租约期间后到请求不进入后端")
    void sameSandboxIsNotOperatedConcurrently() throws InterruptedException {
        RecordingBackend backend = new RecordingBackend();
        AtomicInteger concurrentPeak = new AtomicInteger();
        AtomicInteger inFlight = new AtomicInteger();
        backend.executionHook.set(() -> {
            int current = inFlight.incrementAndGet();
            concurrentPeak.accumulateAndGet(current, Math::max);
            try {
                Thread.sleep(60);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                inFlight.decrementAndGet();
            }
            return new SandboxExecution(0, "ok", false);
        });
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "leaseWaitPolicy", "WAIT",
                "leaseWaitSeconds", 0)));
        capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        Runnable first = () -> {
            capability.execute("session-1", "sandbox-1", "echo first", "exec-1");
        };
        Runnable second = () -> {
            capability.execute("session-1", "sandbox-1", "echo second", "exec-2");
        };
        Thread threadOne = new Thread(first);
        Thread threadTwo = new Thread(second);
        threadOne.start();
        Thread.sleep(20);
        threadTwo.start();
        threadOne.join();
        threadTwo.join();

        assertThat(concurrentPeak.get())
                .as("同一沙箱在任一时刻至多被一个执行占用")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("5.10 租约在执行结束后被释放 —— 后续请求可正常执行")
    void leaseIsReleasedAfterExecution() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "leaseWaitPolicy", "REJECT")));
        capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        SandboxExecution first = capability.execute(
                "session-1", "sandbox-1", "echo first", "exec-1");
        SandboxExecution second = capability.execute(
                "session-1", "sandbox-1", "echo second", "exec-2");

        assertThat(first.exitCode()).isZero();
        assertThat(second.exitCode())
                .as("前一个执行结束后租约必须释放，后到请求可正常执行")
                .isZero();
    }

    // ---- 5.11 会话隔离与产物回收 ------------------------------------------------------

    @Test
    @DisplayName("5.11 跨会话访问沙箱被拒绝")
    void crossSessionAccessIsRejected() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        assertThatThrownBy(() -> capability.execute(
                "session-bob", "sandbox-1", "echo hack", "exec-1"))
                .as("会话 B 不得操作会话 A 的沙箱")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不属于当前会话");
        assertThatThrownBy(() -> capability.deliverArtifact(
                "session-bob", "sandbox-1", "/workspace/out.txt", "/artifacts"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.11 产物投递记录含来源会话与来源沙箱")
    void artifactDeliveryRecordCarriesSourceSessionAndSandbox() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "artifactTargets", List.of("/artifacts"))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        ArtifactDelivery delivery = capability.deliverArtifact(
                "session-alice", "sandbox-1", "/workspace/out.txt", "/artifacts");

        assertThat(delivery.sourceSessionId()).isEqualTo("session-alice");
        assertThat(delivery.sourceSandboxId()).isEqualTo("sandbox-1");
        assertThat(delivery.target()).isEqualTo("/artifacts");
        assertThat(capability.artifactDeliveries())
                .as("产物记录必须留在能力上，可被审计")
                .hasSize(1);
    }

    @Test
    @DisplayName("5.11 未投递的文件随沙箱回收一并清理")
    void undeliveredFilesAreCleanedUpOnReclamation() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);
        backend.files.add("/workspace/undelivered.txt");

        capability.reclaim("session-alice", "sandbox-1");

        assertThat(backend.destroyedCount())
                .as("回收必须真正销毁沙箱")
                .isEqualTo(1);
        assertThat(backend.files)
                .as("未投递的临时文件随沙箱回收一并清理")
                .isEmpty();
    }

    // ---- 5.12 后端切换与定义中立性 ---------------------------------------------------

    @Test
    @DisplayName("5.12 容器化与编排集群后端共用同一份智能体定义")
    void bothBackendsShareTheSameAgentDefinition() {
        AgentSpec sharedSpec = spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "timeoutSeconds", 30));

        SandboxCapability containerCapability = new SandboxCapability(new RecordingBackend());
        SandboxCapability clusterCapability = new SandboxCapability(new RecordingBackend());
        SandboxFixture containerFixture = new SandboxFixture(containerCapability);
        SandboxFixture clusterFixture = new SandboxFixture(clusterCapability);
        containerFixture.assemble(sharedSpec);
        clusterFixture.assemble(sharedSpec);

        containerCapability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);
        clusterCapability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        assertThat(containerFixture.assembledSpec())
                .as("两个后端共用同一份定义")
                .isEqualTo(clusterFixture.assembledSpec());
        assertThat(containerCapability.policy())
                .as("两个后端的策略对象必须等价")
                .isEqualTo(clusterCapability.policy());
    }

    @Test
    @DisplayName("5.12 定义与策略对象中均不出现具体后端标识")
    void definitionAndPolicyCarryNoBackendIdentifier() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        AgentSpec assembled = fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "cpuLimit", 1.0d,
                "memoryLimitMb", 512,
                "ephemeralStorageMb", 1024,
                "timeoutSeconds", 60,
                "leaseWaitPolicy", "WAIT",
                "leaseWaitSeconds", 5,
                "artifactTargets", List.of("/artifacts"))));
        String definitionText = assembled.capabilities().get(0).config().toString();
        assertThat(definitionText.toLowerCase(java.util.Locale.ROOT))
                .as("定义中不得出现具体后端标识")
                .doesNotContain("docker")
                .doesNotContain("kubernetes")
                .doesNotContain("kubectl");

        String policyText = capability.policy().toString().toLowerCase(java.util.Locale.ROOT);
        assertThat(policyText)
                .as("策略对象中不得出现具体后端标识")
                .doesNotContain("docker")
                .doesNotContain("kubernetes")
                .doesNotContain("kubectl");
    }

    @Test
    @DisplayName("5.12 部署环境无集群时改用另一后端无需改动上层代码")
    void switchingBackendNeedsNoUpperLayerChange() {
        AgentSpec sharedSpec = spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE)));

        // 部署配置把后端从「容器化」改为「编排集群」——
        // 上层（能力与定义）不改动，只换注入的后端实现。
        SandboxCapability containerCapability = new SandboxCapability(new RecordingBackend());
        SandboxCapability clusterCapability = new SandboxCapability(new RecordingBackend());
        SandboxFixture containerFixture = new SandboxFixture(containerCapability);
        SandboxFixture clusterFixture = new SandboxFixture(clusterCapability);
        containerFixture.assemble(sharedSpec);
        clusterFixture.assemble(sharedSpec);

        containerCapability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);
        clusterCapability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE);

        assertThat(containerCapability.instances().keySet())
                .as("两个后端产生的隔离标识完全一致 —— 上层无需改动")
                .isEqualTo(clusterCapability.instances().keySet());
    }

    @Test
    @DisplayName("5.12 指定的沙箱后端在当前环境不存在时装配期失败，不静默回退")
    void unavailableBackendFailsAtAssemblyTime() {
        SandboxCapability capability = new SandboxCapability(new UnavailableBackend());
        SandboxFixture fixture = new SandboxFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec(Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用");
    }

    @Test
    @DisplayName("5.12 沙箱后端注册表在找不到后端时报错并指明不可用")
    void backendRegistryFailsWhenBackendIsAbsent() {
        SandboxBackendRegistry registry = new SandboxBackendRegistry()
                .register(new RecordingBackend());

        assertThat(registry.resolve(RecordingBackend.BACKEND_ID)).isNotNull();
        assertThatThrownBy(() -> registry.resolve("no-such-backend"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用");
    }

    // ---- 反证与配置 ------------------------------------------------------------------

    @Test
    @DisplayName("反证：能力未注册时其沙箱入口不可用")
    void capabilityIsInertWhenNotRegistered() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);

        assertThatThrownBy(() -> capability.createSandbox("session-1", "sandbox-1", ALLOWED_IMAGE))
                .isInstanceOf(IllegalStateException.class);
        assertThat(backend.createdCount())
                .as("未装配的能力不得创建任何沙箱")
                .isZero();
    }

    @Test
    @DisplayName("装配失败后不留半装配状态")
    void assemblyFailureLeavesNoResidualState() {
        SandboxCapability capability = new SandboxCapability(new UnavailableBackend());
        SandboxFixture fixture = new SandboxFixture(capability);

        assertThatThrownBy(() -> fixture.assemble(spec(Map.of())))
                .isInstanceOf(IllegalStateException.class);

        assertThat(capability.assembled()).isFalse();
        assertThatThrownBy(() -> capability.createSandbox(
                "session-1", "sandbox-1", ALLOWED_IMAGE))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("配置非法时被拒绝")
    void invalidConfigurationIsRejected() {
        SandboxCapability capability = new SandboxCapability(new RecordingBackend());

        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("timeoutSeconds", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("timeoutSeconds");
        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("cpuLimit", 0.0d)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cpuLimit");
        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("memoryLimitMb", -1)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("memoryLimitMb");
        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("ephemeralStorageMb", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ephemeralStorageMb");
        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("leaseWaitPolicy", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leaseWaitPolicy");
    }

    // ---- 配置键生效性守护（审查 Important 2 / Important 3 的同类问题）---------------------

    @Test
    @DisplayName("配置键生效性：artifactTargets 未声明的目标必须被拒绝")
    void artifactDeliveryToUndeclaredTargetIsRejected() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "artifactTargets", List.of("/artifacts"))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        assertThatThrownBy(() -> capability.deliverArtifact(
                "session-alice", "sandbox-1", "/workspace/out.txt", "/未声明的目标"))
                .as("未在 artifactTargets 中声明的目标必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不在声明的清单内");
        assertThat(backend.deliveredArtifacts)
                .as("被拒绝的投递不得抵达后端")
                .isEmpty();
        assertThat(capability.artifactDeliveries())
                .as("被拒绝的投递不得留下记录")
                .isEmpty();
    }

    @Test
    @DisplayName("配置键生效性：未配置 artifactTargets 时任何投递都被拒绝")
    void artifactDeliveryWithoutDeclaredTargetsIsRejected() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        assertThatThrownBy(() -> capability.deliverArtifact(
                "session-alice", "sandbox-1", "/workspace/out.txt", "/artifacts"))
                .as("没声明就不许投 —— 与镜像白名单同构的保守默认")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("配置键生效性：idleTimeoutSeconds 生效 —— 空闲超时的沙箱被回收")
    void idleTimeoutReclaimsIdleSandbox() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend, FIXED_CLOCK);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "idleTimeoutSeconds", 60)));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        assertThat(capability.reclaimIdleSandboxes())
                .as("未到空闲时限的沙箱不得被回收")
                .isZero();
        assertThat(backend.destroyedCount())
                .as("未到空闲时限不得销毁")
                .isZero();

        // 时钟前移 120 秒 —— 超过 60 秒的空闲回收时限。
        FIXED_CLOCK.advance(Duration.ofSeconds(120));

        assertThat(capability.reclaimIdleSandboxes())
                .as("空闲超时的沙箱必须被回收")
                .isEqualTo(1);
        assertThat(backend.destroyedCount())
                .as("空闲回收必须真正销毁沙箱")
                .isEqualTo(1);
        assertThat(capability.instances())
                .as("被回收的沙箱不得留在实例表中")
                .isEmpty();
    }

    @Test
    @DisplayName("配置键生效性：未配置 idleTimeoutSeconds 时不做空闲回收")
    void idleReclamationIsDisabledByDefault() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend, FIXED_CLOCK);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of("imageWhitelist", List.of(ALLOWED_IMAGE))));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        FIXED_CLOCK.advance(Duration.ofHours(24));

        assertThat(capability.reclaimIdleSandboxes())
                .as("未配置空闲回收时长时不得自动回收")
                .isZero();
        assertThat(backend.destroyedCount())
                .as("未配置空闲回收时长时不得销毁")
                .isZero();
    }

    @Test
    @DisplayName("配置键生效性：isolation 落到策略对象上")
    void isolationModeIsCarriedIntoThePolicy() {
        RecordingBackend backend = new RecordingBackend();
        SandboxCapability capability = new SandboxCapability(backend);
        SandboxFixture fixture = new SandboxFixture(capability);
        fixture.assemble(spec(Map.of(
                "imageWhitelist", List.of(ALLOWED_IMAGE),
                "isolation", "PROCESS")));
        capability.createSandbox("session-alice", "sandbox-1", ALLOWED_IMAGE);

        assertThat(backend.lastPolicy().isolation())
                .as("isolation 配置必须落到传给后端的策略上")
                .isEqualTo(SandboxPolicy.Isolation.PROCESS);
    }

    @Test
    @DisplayName("配置键生效性：isolation 取值非法时被拒绝")
    void invalidIsolationModeIsRejected() {
        SandboxCapability capability = new SandboxCapability(new RecordingBackend());

        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("isolation", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("isolation");
        assertThatThrownBy(() -> capability.validate(
                context(spec(Map.of("idleTimeoutSeconds", -1)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idleTimeoutSeconds");
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(Map<String, Object> config) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata("agent", "1.0.0", "描述", "owner"),
                new ModelSpec("openai", "gpt-4o", Map.of(), "gpt-4o-mini", null, null, 120_000L),
                "基础提示词",
                List.of(new CapabilitySpec("sandbox", config)),
                List.of(),
                List.of(),
                List.of(),
                new SessionPolicy(1_800_000L, 50, 20, false));
    }

    /** 构造一个根上下文。 */
    private static CapabilityContext context(AgentSpec spec) {
        return new Context(spec, null, new ArrayList<>());
    }

    /** 沙箱能力的装配夹具。 */
    private static final class SandboxFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        /** 本次装配的定义。 */
        private AgentSpec assembledSpec;

        SandboxFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        /**
         * 装配并返回本次装配所用的定义。
         *
         * @param spec 待装配的定义
         * @return 本次装配所用的定义
         */
        AgentSpec assemble(AgentSpec spec) {
            this.assembledSpec = spec;
            CapabilityAssembly assembly = registry.assemble(spec, new Context(spec, null, fragments));
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
            HarnessAgentFacade.create((HarnessAgentBuilder) assembly.builder());
            return spec;
        }

        AgentSpec assembledSpec() {
            return assembledSpec;
        }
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

    /** 执行钩子 —— 允许测试在执行过程中注入并发的第二个请求。 */
    @FunctionalInterface
    private interface ExecutionHook {

        /**
         * 执行钩子逻辑。
         *
         * @return 本次执行的结果
         */
        SandboxExecution run();
    }

    /** 记录调用的后端 —— 用于断言「后端确实被调用 / 未被调用」。 */
    private static class RecordingBackend implements SandboxBackend {

        /** 后端标识。 */
        static final String BACKEND_ID = "recording";

        /** 创建次数。 */
        private final AtomicInteger created = new AtomicInteger();

        /** 销毁次数。 */
        private final AtomicInteger destroyed = new AtomicInteger();

        /** 最近一次创建时传入的策略。 */
        private final AtomicReference<SandboxPolicy> lastPolicy = new AtomicReference<>();

        /** 沙箱内的文件。 */
        final List<String> files = new ArrayList<>();

        /** 已投递的产物 —— 键为「文件路径 → 目标」。 */
        final List<String> deliveredArtifacts = new ArrayList<>();

        /** 执行结果。 */
        final AtomicReference<SandboxExecution> executionResult =
                new AtomicReference<>(new SandboxExecution(0, "ok", false));

        /** 执行钩子 —— 用于构造并发场景。 */
        final AtomicReference<ExecutionHook> executionHook = new AtomicReference<>();

        /** 第二个执行的���果 —— 用于断言占用提示。 */
        final AtomicReference<SandboxExecution> secondExecution = new AtomicReference<>();

        /** 能力引用 —— 供执行钩子回调。 */
        final AtomicReference<SandboxCapability> capabilityRef = new AtomicReference<>();

        @Override
        public String id() {
            return BACKEND_ID;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public SandboxInstance create(SandboxIsolationKey key, String image, SandboxPolicy policy) {
            created.incrementAndGet();
            lastPolicy.set(policy);
            return new SandboxInstance(key, image, BACKEND_ID);
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            ExecutionHook hook = executionHook.get();
            if (hook != null) {
                return hook.run();
            }
            return executionResult.get();
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
            destroyed.incrementAndGet();
            files.clear();
        }

        @Override
        public List<String> listFiles(SandboxIsolationKey key) {
            return List.copyOf(files);
        }

        @Override
        public byte[] readFile(SandboxIsolationKey key, String filePath) {
            return new byte[0];
        }

        @Override
        public void deliverArtifact(SandboxIsolationKey key, String filePath, String target) {
            deliveredArtifacts.add(filePath + " -> " + target);
            files.remove(filePath);
        }

        int createdCount() {
            return created.get();
        }

        int destroyedCount() {
            return destroyed.get();
        }

        SandboxPolicy lastPolicy() {
            return lastPolicy.get();
        }
    }

    /** 不可用的后端 —— 用于验证装配期失败。 */
    private static final class UnavailableBackend extends RecordingBackend {

        @Override
        public String id() {
            return "unavailable";
        }

        @Override
        public boolean available() {
            return false;
        }
    }

    /** 可推进的固定时钟 —— 让时间相关的断言不依赖挂钟。 */
    private static final class AdjustableClock extends Clock {

        /** 当前时刻。 */
        private Instant now;

        AdjustableClock(Instant start) {
            this.now = start;
        }

        /**
         * 把时钟前移指定时长。
         *
         * @param duration 前移时长
         */
        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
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
