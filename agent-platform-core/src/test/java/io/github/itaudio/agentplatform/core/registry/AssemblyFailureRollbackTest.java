package io.github.itaudio.agentplatform.core.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.capability.memory.LongTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.ShortTermMemoryCapability;
import io.github.itaudio.agentplatform.core.capability.memory.WorkingMemoryCapability;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 装配失败路径的<b>回滚</b>守护。
 *
 * <p><b>被测对象</b>：{@link DefaultCapabilityRegistry} 的失败语义。
 *
 * <p><b>为什么要有这条守护</b>：审查实测发现，
 * 逐个 {@code apply} 的循环没有 try/catch、也没有回滚 ——
 * 第 N 个能力 {@code apply} 抛异常时，前 N-1 个能力已经 {@code apply} 成功
 * （装配态置为「已装配」），异常直接抛出。
 * 于是装配失败（<b>没有</b>产出智能体实例）之后，
 * 长期记忆层仍然<b>完全可用</b>，{@code remember()} 成功写入存储 ——
 * 这违背「装配失败 SHALL NOT 产生可运行的智能体实例」，
 * 也违背「未声明的记忆层不产生任何存储与读写行为」。
 *
 * <p><b>修法</b>：失败时对全部已注册能力再调一次
 * {@link AgentCapability#onAssemblyStart()}，
 * 使全部能力一致回到「未装配」态后重新抛出原异常。
 */
class AssemblyFailureRollbackTest {

    @org.junit.jupiter.api.BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    @Test
    @DisplayName("装配失败后，已装配成功的记忆能力必须回到不可用状态")
    void failedAssemblyLeavesNoAssembledMemoryCapability() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(longTermStore);
        DefaultCapabilityRegistry registry = registry(longTerm);

        // 先让长期记忆成功装配 —— 它排在失败能力之前。
        registry.register(new FailingCapability("tracing"));

        assertThatThrownBy(() -> registry.assemble(spec("memory.longterm", "tracing"), context()))
                .as("失败能力应把装配打断")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("故意失败");

        // 装配失败 ⇒ 没有智能体实例产出 ⇒ 记忆层不得仍然可用。
        assertThat(longTerm.assembled())
                .as("装配失败后，已装配成功的记忆能力必须回到未装配态")
                .isFalse();
        assertThatThrownBy(() -> longTerm.remember("不应被写入的记忆"))
                .as("装配失败后记忆层不得保留任何可用的读写入口")
                .isInstanceOf(IllegalStateException.class);
        assertThat(longTermStore.search("记忆", 10))
                .as("装配失败后不得产生任何存储写入")
                .isEmpty();
    }

    @Test
    @DisplayName("装配失败后，失败能力自身也不得留下装配态")
    void failedCapabilityAlsoReturnsToNotAssembled() {
        FailingCapability failing = new FailingCapability("tracing");
        DefaultCapabilityRegistry registry = registry(failing);

        assertThatThrownBy(() -> registry.assemble(spec("tracing"), context()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(failing.assembled)
                .as("失败能力自身也不得留下装配态")
                .isFalse();
    }

    @Test
    @DisplayName("反证：失败能力排在长期记忆之前时，长期记忆从未被装配 —— 不可用")
    void capabilityFailingBeforeMemoryNeverBecomesAssembled() {
        LongTermMemoryCapability longTerm =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        FailingCapability failing = new FailingCapability("tracing");
        DefaultCapabilityRegistry registry = registry(longTerm);
        registry.register(failing);

        assertThatThrownBy(() -> registry.assemble(spec("tracing", "memory.longterm"), context()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(longTerm.assembled()).isFalse();
        assertThatThrownBy(() -> longTerm.remember("不应被写入的记忆"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("反证：装配成功时记忆能力仍可用 —— 证明回滚不是把能力永久关掉")
    void successfulAssemblyStillEnablesMemoryCapability() {
        LongTermMemoryCapability longTerm =
                new LongTermMemoryCapability(new InMemoryLongTermStore(scopeOf("alice")));
        DefaultCapabilityRegistry registry = registry(longTerm);

        registry.assemble(spec("memory.longterm"), context());

        assertThat(longTerm.assembled()).isTrue();
        assertThat(longTerm.remember("记忆")).isNotNull();
    }

    @Test
    @DisplayName("装配失败后重新装配成功 —— 失败不留下永久污染")
    void failedAssemblyDoesNotPreventLaterSuccessfulAssembly() {
        InMemoryLongTermStore longTermStore = new InMemoryLongTermStore(scopeOf("alice"));
        LongTermMemoryCapability longTerm = new LongTermMemoryCapability(longTermStore);
        FailingCapability failing = new FailingCapability("tracing");
        DefaultCapabilityRegistry registry = registry(longTerm);
        registry.register(failing);

        assertThatThrownBy(() -> registry.assemble(spec("memory.longterm", "tracing"), context()))
                .isInstanceOf(IllegalStateException.class);

        // 失败能力这次不失败了 —— 重新装配应当成功。
        failing.failing = false;
        registry.assemble(spec("memory.longterm"), context());

        assertThat(longTerm.assembled()).isTrue();
        assertThat(longTerm.remember("记忆")).isNotNull();
    }

    /** 构造注册表（带一个始终成功的能力）。 */
    private static DefaultCapabilityRegistry registry(AgentCapability... capabilities) {
        DefaultCapabilityRegistry registry =
                new DefaultCapabilityRegistry(io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder::new);
        registry.register(new ShortTermMemoryCapability());
        registry.register(new WorkingMemoryCapability());
        for (AgentCapability capability : capabilities) {
            registry.register(capability);
        }
        return registry;
    }

    /** 构造固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }

    /** 构造一份最小可用的智能体定义。 */
    private static AgentSpec spec(String... capabilityIds) {
        List<CapabilitySpec> capabilities = new ArrayList<>();
        for (String id : capabilityIds) {
            capabilities.add(new CapabilitySpec(id, Map.of()));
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

    /** 构造一个根上下文。 */
    private static CapabilityContext context() {
        return TestContexts.root(spec());
    }

    /**
     * 故意在 {@code apply} 阶段失败的能力。
     *
     * <p>它记录自己的装配态，用来观察「失败前已 apply 成功的能力」的状态。
     */
    private static final class FailingCapability implements AgentCapability {

        private final String capabilityId;

        /** 是否失败 —— 可切换，用于「失败后重新装配」的反证。 */
        private boolean failing = true;

        /** 是否已装配。 */
        private boolean assembled;

        FailingCapability(String capabilityId) {
            this.capabilityId = capabilityId;
        }

        @Override
        public String id() {
            return capabilityId;
        }

        @Override
        public void onAssemblyStart() {
            this.assembled = false;
        }

        @Override
        public void validate(CapabilityContext context) {
            // 校验不失败 —— 失败发生在装配阶段
        }

        @Override
        public void apply(CapabilityContext context, AgentBuilder builder) {
            if (failing) {
                throw new IllegalStateException("故意失败的能力: " + capabilityId);
            }
            this.assembled = true;
        }
    }
}
