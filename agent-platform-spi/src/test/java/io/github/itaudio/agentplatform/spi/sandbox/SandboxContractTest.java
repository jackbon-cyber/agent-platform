package io.github.itaudio.agentplatform.spi.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 沙箱契约的语义守护（5.9、5.10、5.11、5.12）。
 *
 * <p><b>本类守护的是契约层的结构性事实</b>：
 * <ul>
 *   <li>隔离标识必须含会话维度（5.11）；</li>
 *   <li>策略对象不得携带后端标识（5.12）；</li>
 *   <li>镜像白名单的精确匹配语义（5.9）。</li>
 * </ul>
 */
class SandboxContractTest {

    /** 构造一份最小策略。 */
    private static SandboxPolicy policy(Set<String> whitelist) {
        return new SandboxPolicy(
                1.0d,
                512,
                1024,
                60,
                0,
                SandboxPolicy.Isolation.CONTAINER,
                whitelist,
                SandboxPolicy.LeaseWaitPolicy.WAIT,
                5,
                Set.of("/artifacts"));
    }

    @Test
    @DisplayName("5.11 隔离标识必须含会话维度 —— 缺会话即拒绝")
    void isolationKeyRequiresSessionDimension() {
        assertThatThrownBy(() -> new SandboxIsolationKey(" ", "sandbox-1"))
                .as("没有会话维度的隔离标识不得成立")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("会话");
        assertThatThrownBy(() -> new SandboxIsolationKey("session-1", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.11 隔离标识的两个维度共同构成唯一标识")
    void isolationKeyCombinesBothDimensions() {
        SandboxIsolationKey key = new SandboxIsolationKey("session-1", "sandbox-1");

        assertThat(key.sessionId()).isEqualTo("session-1");
        assertThat(key.sandboxId()).isEqualTo("sandbox-1");
        assertThat(key.compositeId())
                .as("复合标识必须同时含两个维度")
                .contains("session-1")
                .contains("sandbox-1");
    }

    @Test
    @DisplayName("5.11 不同会话下的同名沙箱是不同实例")
    void sameSandboxIdInDifferentSessionsAreDifferentInstances() {
        SandboxIsolationKey alice = new SandboxIsolationKey("session-alice", "sandbox-1");
        SandboxIsolationKey bob = new SandboxIsolationKey("session-bob", "sandbox-1");

        assertThat(alice).isNotEqualTo(bob);
        assertThat(alice.compositeId()).isNotEqualTo(bob.compositeId());
    }

    @Test
    @DisplayName("5.9 镜像白名单为精确匹配 —— 前缀相同但不在白名单内的镜像不被放行")
    void imageWhitelistIsExactMatch() {
        SandboxPolicy policy = policy(Set.of("registry.example.com/team/app:1.0"));

        assertThat(policy.imageAllowed("registry.example.com/team/app:1.0")).isTrue();
        assertThat(policy.imageAllowed("registry.example.com/team/app:latest"))
                .as("不同 tag 不算命中")
                .isFalse();
        assertThat(policy.imageAllowed("evil.example.com/team/app:1.0"))
                .as("白名单外镜像不得放行")
                .isFalse();
    }

    @Test
    @DisplayName("5.9 空白名单意味着不允许任何镜像")
    void emptyWhitelistAllowsNothing() {
        SandboxPolicy policy = policy(Set.of());

        assertThat(policy.imageAllowed("registry.example.com/app:1.0")).isFalse();
    }

    @Test
    @DisplayName("5.12 策略对象不携带后端标识")
    void policyCarriesNoBackendIdentifier() {
        SandboxPolicy policy = policy(Set.of("app:1.0"));

        List<String> componentNames = java.util.Arrays.stream(
                        SandboxPolicy.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toList();
        assertThat(componentNames)
                .as("策略对象中不得出现 backend 之类的字段 —— 后端由部署配置决定")
                .doesNotContain("backend", "backendId", "provider", "executor");
    }

    @Test
    @DisplayName("5.12 后端契约的实现类不得在契约上暴露后端标识字段")
    void backendContractDeclaresNoBackendSpecificField() {
        List<String> methodNames = java.util.Arrays.stream(SandboxBackend.class.getMethods())
                .map(java.lang.reflect.Method::getName)
                .distinct()
                .toList();

        assertThat(methodNames)
                .as("契约方法集中不得出现与具体后端绑定的入口")
                .doesNotContain("docker", "kubectl", "pod", "container");
    }

    @Test
    @DisplayName("策略的资源上限必须为正数")
    void policyRejectsNonPositiveResourceLimits() {
        assertThatThrownBy(() -> new SandboxPolicy(
                0.0d, 512, 1024, 60, 0, SandboxPolicy.Isolation.CONTAINER,
                Set.of(), SandboxPolicy.LeaseWaitPolicy.WAIT, 5, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SandboxPolicy(
                1.0d, 0, 1024, 60, 0, SandboxPolicy.Isolation.CONTAINER,
                Set.of(), SandboxPolicy.LeaseWaitPolicy.WAIT, 5, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SandboxPolicy(
                1.0d, 512, 0, 60, 0, SandboxPolicy.Isolation.CONTAINER,
                Set.of(), SandboxPolicy.LeaseWaitPolicy.WAIT, 5, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SandboxPolicy(
                1.0d, 512, 1024, 0, 0, SandboxPolicy.Isolation.CONTAINER,
                Set.of(), SandboxPolicy.LeaseWaitPolicy.WAIT, 5, Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SandboxPolicy(
                1.0d, 512, 1024, 60, -1, SandboxPolicy.Isolation.CONTAINER,
                Set.of(), SandboxPolicy.LeaseWaitPolicy.WAIT, 5, Set.of()))
                .as("空闲回收时长不能为负数")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("产物投递记录含来源会话与来源沙箱")
    void artifactDeliveryCarriesSourceSessionAndSandbox() {
        ArtifactDelivery delivery = new ArtifactDelivery(
                "artifact-1",
                new SandboxIsolationKey("session-1", "sandbox-1"),
                "/workspace/out.txt",
                "/artifacts",
                java.time.Instant.parse("2026-11-10T00:00:00Z"));

        assertThat(delivery.sourceSessionId()).isEqualTo("session-1");
        assertThat(delivery.sourceSandboxId()).isEqualTo("sandbox-1");
        assertThat(delivery.target()).isEqualTo("/artifacts");
    }

    @Test
    @DisplayName("执行结果区分超时与失败")
    void executionDistinguishesTimeoutFromFailure() {
        assertThat(new SandboxExecution(0, "ok", false).succeeded()).isTrue();
        assertThat(new SandboxExecution(1, "boom", false).succeeded()).isFalse();
        assertThat(new SandboxExecution(0, "timeout", true).succeeded())
                .as("超时的执行不算成功")
                .isFalse();
    }
}
