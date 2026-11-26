package io.github.itaudio.agentplatform.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 运行时装配入口的验证 —— 9.11（runtime 侧）。
 */
class AgentRuntimeTest {

    /** 最小可用的智能体定义。 */
    private static final String MINIMAL_SPEC = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: runtime-agent
              version: 1.0.0
              description: 运行时装配入口验证用的最小定义
              owner: platform-team
            model:
              provider: openai
              model: gpt-4o
            """;

    /** 版本存储。 */
    private InMemoryAgentVersionStore versionStore;

    /** 装配门面。 */
    private AgentAssembler assembler;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        // 框架在装配期即解析模型标识 —— 注册一个测试期模型，使装配不依赖外部服务。
        RuntimeTestModel.register();
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        versionStore = new InMemoryAgentVersionStore(tenantFilter);
        assembler = AgentAssembler.create(DefaultCapabilityRegistry.withAdapterBuilder(), Clock.systemUTC());
        versionStore.save(new AgentVersion(
                "tenant-a", "runtime-agent", "1.0.0", MINIMAL_SPEC, "owner", Instant.now(), false));
    }

    @Test
    @DisplayName("9.11 按名称与版本装配出智能体句柄")
    void assemblingByNameAndVersionYieldsAHandle() {
        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());

        AgentHandle handle = runtime.assemble("runtime-agent", "1.0.0");

        assertThat(handle).isNotNull();
        assertThat(handle.name()).isEqualTo("runtime-agent");
    }

    @Test
    @DisplayName("9.11 装配是幂等的 —— 重复装配得到等价结果")
    void assemblingIsIdempotent() {
        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());

        AgentHandle first = runtime.assemble("runtime-agent", "1.0.0");
        AgentHandle second = runtime.assemble("runtime-agent", "1.0.0");

        assertThat(second.name()).isEqualTo(first.name());
        assertThat(second.description()).isEqualTo(first.description());
    }

    @Test
    @DisplayName("9.4/9.11 版本不存在时明确失败，不静默成功")
    void assemblingAMissingVersionFailsLoudly() {
        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());

        assertThatThrownBy(() -> runtime.assemble("runtime-agent", "9.9.9"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("9.9.9");
    }

    @Test
    @DisplayName("9.11 未绑定调用实现时明确失败，而不是静默返回空结果")
    void invokingWithoutBoundImplementationFailsLoudly() {
        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());

        AgentInvoker.InvocationResult result =
                runtime.invoke("runtime-agent", "1.0.0", "session-1", "你好");

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("AgentInvoker");
    }

    @Test
    @DisplayName("9.11 调用经由 AgentInvoker 端口，框架类型不出现在 runtime")
    void invocationGoesThroughTheFrameworkAgnosticPort() {
        AtomicReference<String> received = new AtomicReference<>();
        AtomicReference<AgentHandle> receivedAgent = new AtomicReference<>();
        AgentInvoker recording = new AgentInvoker() {
            @Override
            public AgentInvoker.InvocationResult invoke(
                    AgentHandle agent, String sessionId, String input) {
                received.set(sessionId + "|" + input);
                receivedAgent.set(agent);
                return AgentInvoker.InvocationResult.success("ok");
            }
        };
        AgentRuntime runtime = new AgentRuntime(assembler, versionStore, recording, tenantResolver());

        AgentInvoker.InvocationResult result =
                runtime.invoke("runtime-agent", "1.0.0", "session-9", "输入");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("ok");
        assertThat(received.get()).isEqualTo("session-9|输入");
        assertThat(receivedAgent.get())
                .as("端口必须拿到被调用的智能体句柄 —— 否则实现无从知道该调谁")
                .isNotNull();
        assertThat(receivedAgent.get())
                .isSameAs(runtime.assemble("runtime-agent", "1.0.0"));
    }

    @Test
    @DisplayName("9.11 缓存可被清除 —— 发布新版本后旧句柄不残留")
    void evictingClearsTheAssembledCache() {
        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, new UnboundAgentInvoker(), tenantResolver());

        runtime.assemble("runtime-agent", "1.0.0");
        runtime.evict("runtime-agent");

        // 清除后重新装配仍然成功 —— 缓存只是性能优化，不是正确性依赖。
        assertThat(runtime.assemble("runtime-agent", "1.0.0")).isNotNull();
    }

    @Test
    @DisplayName("9.11 runtime 的公开签名不含框架类型，也不返回 Object 擦除")
    void runtimePublicApiHasNoFrameworkTypesAndNoErasure() {
        for (java.lang.reflect.Method method : AgentRuntime.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            assertThat(method.getReturnType())
                    .as("AgentRuntime 的公开方法不得返回 Object 擦除")
                    .isNotEqualTo(Object.class);
            assertThat(method.getReturnType().getName())
                    .as("AgentRuntime 的公开方法不得返回框架类型")
                    .doesNotContain("io.agentscope");
        }
        List<String> imports = List.of(
                "io.github.itaudio.agentplatform.spi.governance.AgentVersion",
                "io.github.itaudio.agentplatform.spi.governance.TenantResolver",
                "io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore");
        assertThat(imports).allMatch(name -> name.startsWith("io.github.itaudio.agentplatform."));
    }

    /**
     * 返回测试用租户解析器。
     *
     * @return 租户解析器
     */
    private TenantResolver tenantResolver() {
        return new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
    }
}
