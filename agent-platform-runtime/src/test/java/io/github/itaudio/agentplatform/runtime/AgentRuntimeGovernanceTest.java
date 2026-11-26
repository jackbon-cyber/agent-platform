package io.github.itaudio.agentplatform.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.store.InMemoryCurrentVersionPointer;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 运行期的审计产出与「当前生效版本」口径一致性 —— 9.9 / 9.4。
 *
 * <p><b>为什么这两件事放在同一个测试类</b>：
 * 它们都是「运行期行为与治理面事实必须对得上」这一条要求的两个侧面 ——
 * 运行成败要真的进审计中心，按名称装配要真的用注册中心的指针。
 */
class AgentRuntimeGovernanceTest {

    /** 最小可用的智能体定义。 */
    private static final String MINIMAL_SPEC = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: governed-agent
              version: 1.0.0
              description: 运行期治理验证用的最小定义
              owner: platform-team
            model:
              provider: openai
              model: gpt-4o
            """;

    /** 版本存储。 */
    private InMemoryAgentVersionStore versionStore;

    /** 装配门面。 */
    private AgentAssembler assembler;

    /** 指针存储。 */
    private CurrentVersionPointer pointer;

    /** 审计记录器 —— 记录运行期动作。 */
    private RecordingAuditRecorder auditRecorder;

    /** 构造测试夹具。 */
    @BeforeEach
    void setUp() {
        RuntimeTestModel.register();
        TenantResolver resolver = new TenantResolver() {
            @Override
            public String currentTenant() {
                return "tenant-a";
            }
        };
        TenantFilter tenantFilter = new TenantFilter(resolver);
        versionStore = new InMemoryAgentVersionStore(tenantFilter);
        assembler = AgentAssembler.create(
                DefaultCapabilityRegistry.withAdapterBuilder(), Clock.systemUTC());
        pointer = new InMemoryCurrentVersionPointer(tenantFilter);
        auditRecorder = new RecordingAuditRecorder();
        versionStore.save(new AgentVersion(
                "tenant-a", "governed-agent", "1.0.0", MINIMAL_SPEC, "owner", Instant.now(), false));
    }

    @Test
    @DisplayName("9.9 成功的运行产出 RUN_SUCCEEDED 审计")
    void aSuccessfulRunIsAuditedAsRunSucceeded() {
        AgentRuntime runtime = runtimeWith(AgentInvoker.ignoringAgent((sessionId, input) -> AgentInvoker.InvocationResult.success("输出")));

        runtime.invoke("governed-agent", "1.0.0", "session-1", "你好");

        assertThat(auditRecorder.actions())
                .as("真实运行产出 RUN_SUCCEEDED 审计")
                .containsExactly(AuditAction.RUN_SUCCEEDED);
        assertThat(auditRecorder.events.get(0).result())
                .isEqualTo(AuditResult.SUCCESS);
    }

    @Test
    @DisplayName("9.9 失败的运行产出 RUN_FAILED 审计")
    void aFailedRunIsAuditedAsRunFailed() {
        AgentRuntime runtime = runtimeWith(AgentInvoker.ignoringAgent((sessionId, input) -> AgentInvoker.InvocationResult.failure("模型不可用")));

        runtime.invoke("governed-agent", "1.0.0", "session-1", "你好");

        assertThat(auditRecorder.actions())
                .as("真实运行产出 RUN_FAILED 审计")
                .containsExactly(AuditAction.RUN_FAILED);
        assertThat(auditRecorder.events.get(0).result())
                .isEqualTo(AuditResult.FAILURE);
    }

    @Test
    @DisplayName("9.9 抛异常的运行也产出 RUN_FAILED 审计")
    void aThrowingRunIsAuditedAsRunFailed() {
        AgentRuntime runtime = runtimeWith(AgentInvoker.ignoringAgent((sessionId, input) -> { throw new IllegalStateException("装配期故障"); }));

        assertThatThrownBy(() -> runtime.invoke("governed-agent", "1.0.0", "session-1", "你好"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(auditRecorder.actions())
                .as("抛异常的运行同样要留下失败痕迹")
                .containsExactly(AuditAction.RUN_FAILED);
    }

    @Test
    @DisplayName("9.4 按名称装配用的是注册中心的指针，而非版本登记顺序")
    void assemblingByNameUsesTheRegistryPointer() {
        // 指针指向 2.0.0 —— 而版本登记顺序里的第一个是 1.0.0。
        // 两者不一致，才能断言「指针说了算」。
        versionStore.save(new AgentVersion(
                "tenant-a", "governed-agent", "2.0.0", MINIMAL_SPEC, "owner", Instant.now(), false));
        pointer.set("governed-agent", "2.0.0");

        AgentRuntime runtime = runtimeWith(AgentInvoker.ignoringAgent((sessionId, input) -> AgentInvoker.InvocationResult.success("输出")));

        // 不指定版本 → 走指针。
        runtime.invoke("governed-agent", null, "session-1", "你好");

        assertThat(auditRecorder.events.get(0).target())
                .as("审计目标里的版本号取自指针 —— 不是「第一个未归档版本」")
                .isEqualTo("governed-agent@2.0.0");
    }

    @Test
    @DisplayName("9.4 指针与版本登记顺序不一致时，装配用指针")
    void thePointerWinsOverTheVersionRegistrationOrder() {
        // 版本表登记顺序：1.0.0 在前，2.0.0 在后；指针却指向 1.0.0。
        versionStore.save(new AgentVersion(
                "tenant-a", "governed-agent", "2.0.0", MINIMAL_SPEC, "owner", Instant.now(), false));
        pointer.set("governed-agent", "1.0.0");

        AgentRuntime runtime = runtimeWith(AgentInvoker.ignoringAgent((sessionId, input) -> AgentInvoker.InvocationResult.success("输出")));
        runtime.invoke("governed-agent", null, "session-1", "你好");

        assertThat(auditRecorder.events.get(0).target())
                .as("指针说了算 —— 不是「第一个未归档版本」")
                .isEqualTo("governed-agent@1.0.0");
    }

    /**
     * 构造带指针与审计出口的运行时装配入口。
     *
     * @param invoker 调用端口替身
     * @return 运行时装配入口
     */
    private AgentRuntime runtimeWith(AgentInvoker invoker) {
        return new AgentRuntime(
                assembler, versionStore, invoker, tenantResolver(), pointer, auditRecorder);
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

    /**
     * 审计记录器替身 —— 记录运行期实际产生的审计事件。
     */
    private static final class RecordingAuditRecorder implements GovernanceAuditRecorder {

        /** 记录的事件。 */
        private final List<RecordedEvent> events = new ArrayList<>();

        @Override
        public void record(
                String actor, AuditAction action, String target, AuditResult result, String detail) {
            events.add(new RecordedEvent(actor, action, target, result, detail));
        }

        /**
         * 返回已记录的动作类型。
         *
         * @return 动作类型列表
         */
        List<AuditAction> actions() {
            List<AuditAction> actions = new ArrayList<>();
            for (RecordedEvent event : events) {
                actions.add(event.action());
            }
            return actions;
        }
    }

    /**
     * 记录下来的审计事件。
     *
     * @param actor  操作主体
     * @param action 动作类型
     * @param target 目标对象
     * @param result 执行结果
     * @param detail 细节描述
     */
    private record RecordedEvent(
            String actor,
            AuditAction action,
            String target,
            AuditResult result,
            String detail) {
    }
}
