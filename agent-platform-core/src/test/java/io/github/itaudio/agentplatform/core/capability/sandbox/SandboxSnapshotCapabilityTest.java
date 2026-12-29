package io.github.itaudio.agentplatform.core.capability.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityConfig;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxExecution;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxInstance;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxIsolationKey;
import io.github.itaudio.agentplatform.spi.sandbox.SandboxPolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 沙箱快照休眠 / 唤醒能力测试 —— P1-1 云端电脑生命周期。
 *
 * <p><b>验证的是能力语义</b>：空闲后是否保存快照而非销毁、
 * 唤醒后是否恢复同一实例、休眠中执行是否自动唤醒、
 * 以及不支持快照的后端是否拒绝而不静默退化。
 */
class SandboxSnapshotCapabilityTest {

    /** 测试用可变时钟。 */
    private static final MutableClock CLOCK = new MutableClock(Instant.parse("2026-12-28T10:00:00Z"));

    @Test
    @DisplayName("happy path：空闲超时触发快照休眠，随后按需唤醒且不重建实例")
    void idleTimeoutSuspendsAndExplicitResumeRestoresTheSameInstance() {
        SnapshotBackend backend = new SnapshotBackend();
        SandboxCapability capability = assembled(backend, Map.of(
                "imageWhitelist", List.of("alpine:3.20"),
                "idleTimeoutSeconds", 60));

        SandboxInstance created = capability.createSandbox("session-a", "desktop", "alpine:3.20");
        assertThat(capability.reclaimIdleSandboxes()).isZero();
        CLOCK.advanceSeconds(61);

        assertThat(capability.reclaimIdleSandboxes()).isEqualTo(1);
        assertThat(backend.destroyed.get()).as("快照休眠不得销毁实例").isZero();
        assertThat(backend.suspended.get()).isEqualTo(1);
        assertThat(capability.suspendedSandboxes())
                .contains(new SandboxIsolationKey("session-a", "desktop"));

        SandboxInstance resumed = capability.resumeSandbox("session-a", "desktop");
        assertThat(resumed).isEqualTo(created);
        assertThat(backend.resumed.get()).isEqualTo(1);
        assertThat(capability.suspendedSandboxes()).isEmpty();
    }

    @Test
    @DisplayName("happy path：休眠中的沙箱收到执行请求时自动唤醒")
    void executionAutomaticallyResumesSuspendedSandbox() {
        SnapshotBackend backend = new SnapshotBackend();
        SandboxCapability capability = assembled(backend, Map.of(
                "imageWhitelist", List.of("alpine:3.20"),
                "idleTimeoutSeconds", 60));
        capability.createSandbox("session-a", "desktop", "alpine:3.20");
        CLOCK.advanceSeconds(61);
        capability.reclaimIdleSandboxes();

        SandboxExecution execution = capability.execute(
                "session-a", "desktop", "echo hello", "call-1");

        assertThat(execution.exitCode()).isZero();
        assertThat(backend.resumed.get()).isEqualTo(1);
        assertThat(capability.suspendedSandboxes()).isEmpty();
    }

    @Test
    @DisplayName("failure path：不支持快照的后端不触发空闲回收，也不谎称可休眠")
    void backendWithoutSnapshotSupportNeverPretendsToSuspend() {
        SnapshotBackend backend = new SnapshotBackend();
        backend.supportsSnapshot = false;
        SandboxCapability capability = assembled(backend, Map.of(
                "imageWhitelist", List.of("alpine:3.20"),
                "idleTimeoutSeconds", 60));
        capability.createSandbox("session-a", "desktop", "alpine:3.20");
        CLOCK.advanceSeconds(61);

        assertThat(capability.reclaimIdleSandboxes())
                .as("不支持快照的后端按既有语义销毁回收，不得谎称进入快照休眠")
                .isEqualTo(1);
        assertThat(backend.destroyed.get()).isEqualTo(1);
        assertThat(capability.suspendedSandboxes()).isEmpty();
        assertThatThrownBy(() -> capability.resumeSandbox("session-a", "desktop"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不存在或不属于当前会话");
    }

    /** 装配能力并返回。 */
    private static SandboxCapability assembled(
            SnapshotBackend backend, Map<String, Object> config) {
        SandboxCapability capability = new SandboxCapability(backend, CLOCK);
        AgentSpec spec = spec(config);
        capability.validate(new TestCapabilityContext(spec));
        capability.apply(new TestCapabilityContext(spec), new NoopBuilder());
        return capability;
    }

    /** 构造声明了沙箱能力的定义。 */
    private static AgentSpec spec(Map<String, Object> config) {
        return new AgentSpec(
                "1.0", "Agent", null, null, "prompt",
                List.of(new CapabilitySpec("sandbox", config)), List.of());
    }

    /** 可推进的测试时钟 —— 避免真实等待空闲回收时长。 */
    private static final class MutableClock extends Clock {

        /** 当前时刻。 */
        private Instant instant;

        MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advanceSeconds(long seconds) {
            instant = instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    /** 支持快照的测试后端。 */
    private static final class SnapshotBackend implements SandboxBackend {

        /** 是否支持快照。 */
        private boolean supportsSnapshot = true;

        /** 休眠次数。 */
        private final AtomicInteger suspended = new AtomicInteger();

        /** 唤醒次数。 */
        private final AtomicInteger resumed = new AtomicInteger();

        /** 销毁次数。 */
        private final AtomicInteger destroyed = new AtomicInteger();

        /** 最近一次策略。 */
        private final AtomicReference<SandboxPolicy> lastPolicy = new AtomicReference<>();

        /** 推进时钟偏移。 */
        void advanceSeconds(long seconds) {
            CLOCK.advanceSeconds(seconds);
        }

        /** 返回推进后的当前时刻。 */
        Instant now() {
            return CLOCK.instant();
        }

        @Override
        public String id() {
            return "snapshot-test";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public boolean supportsSnapshot() {
            return supportsSnapshot;
        }

        @Override
        public SandboxInstance create(
                SandboxIsolationKey key, String image, SandboxPolicy policy) {
            lastPolicy.set(policy);
            return new SandboxInstance(key, image, id());
        }

        @Override
        public SandboxExecution execute(SandboxIsolationKey key, String command) {
            return new SandboxExecution(0, "ok", false);
        }

        @Override
        public void suspend(SandboxIsolationKey key) {
            suspended.incrementAndGet();
        }

        @Override
        public void resume(SandboxIsolationKey key) {
            resumed.incrementAndGet();
        }

        @Override
        public void destroy(SandboxIsolationKey key) {
            destroyed.incrementAndGet();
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

    /** 最小能力上下文。 */
    private static final class TestCapabilityContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 提示词片段收集域。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        TestCapabilityContext(AgentSpec spec) {
            this.spec = spec;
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
        public void contributePrompt(PromptPriority priority, String content) {
            if (priority == null || content == null || content.isBlank()) {
                return;
            }
            fragments.add(new PromptFragment(priority, content));
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        @Override
        public CapabilityContext child(String capabilityId) {
            return this;
        }
    }

    /** 空构建器 —— 快照能力不使用构建器。 */
    private static final class NoopBuilder implements AgentBuilder {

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
    }
}
