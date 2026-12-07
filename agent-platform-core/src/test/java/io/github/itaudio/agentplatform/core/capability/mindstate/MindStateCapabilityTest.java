package io.github.itaudio.agentplatform.core.capability.mindstate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.adapter.HarnessAgentBuilder;
import io.github.itaudio.agentplatform.adapter.mindstate.local.InMemoryMindStateAdapter;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 心智状态能力的守护测试。
 *
 * <p><b>它防的是什么缺陷</b>：
 * 心智状态能力可能<b>已注册</b>但当前定义<b>未声明</b>它。
 * 若读写入口不加门禁，「未启用」就只是「恰好没人调」——
 * 而 spec 要求「未启用的记忆层 SHALL NOT 产生任何存储与读写行为」。
 * 门禁必须在<b>结构上</b>成立，因此由本测试断言。
 */
class MindStateCapabilityTest {

    /** 作用域解析器 —— 固定租户与主体。 */
    private static final ScopeResolver SCOPE_RESOLVER =
            () -> new MemoryScope("tenant-1", "alice");

    /**
     * 构造一条心智状态记录。
     *
     * @param id 状态标识
     * @return 记录
     */
    private static MindStateRecord record(String id) {
        return new MindStateRecord(
                id, "tenant-1", "alice", "emotion", "焦虑", 0.9, Instant.now(), false);
    }

    @Test
    @DisplayName("能力 未声明时不产生任何存储与读写行为")
    void undeclaredCapabilityHasNoBehavior() {
        MindStateCapability capability =
                new MindStateCapability(new InMemoryMindStateAdapter(SCOPE_RESOLVER));

        assertThatThrownBy(() -> capability.remember(record("state-1")))
                .as("未声明的心智状态能力不得产生写入行为")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未被装配");
        assertThatThrownBy(() -> capability.statesOf("emotion"))
                .as("未声明的心智状态能力不得产生读取行为")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.find("state-1"))
                .as("未声明的心智状态能力不得产生读取行为")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.deleteAll())
                .as("未声明的心智状态能力不得产生删除行为")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> capability.correct("state-1", "user"))
                .as("未声明的心智状态能力不得产生纠正行为")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("能力 装配后读写走注册表")
    void declaredCapabilityReadsThroughRegistry() {
        MindStateRegistry registry = new MindStateRegistry();
        registry.register("memory.mindstate.in-memory",
                new InMemoryMindStateAdapter(SCOPE_RESOLVER));
        MindStateCapability capability = new MindStateCapability(
                registry, new InMemoryMindStateAdapter(SCOPE_RESOLVER));
        capability.onAssemblyStart();
        capability.apply(contextWith(Map.of()), new HarnessAgentBuilder());

        MindStateRecord written = capability.remember(record("state-1"));

        assertThat(written.id())
                .as("写入的记录标识必须原样返回")
                .isEqualTo("state-1");
        assertThat(capability.find("state-1"))
                .as("装配后写入必须能读回 —— 否则「能力与门面各存一份」的状态分叉就存在了")
                .isPresent();
    }

    @Test
    @DisplayName("能力 未装配时存储入口不可用")
    void storeEntryIsUnavailableBeforeAssembly() {
        InMemoryMindStateAdapter store = new InMemoryMindStateAdapter(SCOPE_RESOLVER);
        MindStateCapability capability = new MindStateCapability(new MindStateRegistry(), store);

        assertThat(capability.assembled())
                .as("新构造的能力处于未装配状态")
                .isFalse();
        assertThatThrownBy(capability::store)
                .as("未装配时不得暴露存储 —— 那等于给了调用方绕过门禁的路")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("能力 配置的存储未注册时装配期失败且不静默回退")
    void unregisteredConfiguredStoreFailsAtAssemblyTime() {
        MindStateRegistry registry = new MindStateRegistry();
        MindStateCapability capability = new MindStateCapability(
                registry, new InMemoryMindStateAdapter(SCOPE_RESOLVER));

        assertThatThrownBy(() -> capability.resolveConfiguredStore("memory.mindstate.pgvector"))
                .as("配置了未注册的存储必须装配期失败 —— 静默回退会让「配置写了却没生效」无人察觉")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("memory.mindstate.pgvector");
    }

    @Test
    @DisplayName("能力 未指定存储时用部署级默认存储")
    void unspecifiedStoreUsesDeploymentDefault() {
        InMemoryMindStateAdapter deploymentStore = new InMemoryMindStateAdapter(SCOPE_RESOLVER);
        MindStateRegistry registry = new MindStateRegistry();
        registry.registerDeploymentDefault(deploymentStore);
        MindStateCapability capability = new MindStateCapability(
                registry, new InMemoryMindStateAdapter(SCOPE_RESOLVER));

        assertThat(capability.resolveConfiguredStore(""))
                .as("未指定存储时必须用部署级默认存储 —— 否则「部署配置选了实现」却不生效")
                .isSameAs(deploymentStore);
    }

    @Test
    @DisplayName("能力 维度可见性配置生效 —— 不可见维度不返回任何状态")
    void invisibleDimensionsAreNotReturned() {
        MindStateCapability capability = new MindStateCapability(
                new MindStateRegistry(), new InMemoryMindStateAdapter(SCOPE_RESOLVER));
        capability.onAssemblyStart();
        capability.apply(contextWith(Map.of(
                MindStateCapability.CONFIG_VISIBLE_DIMENSIONS, List.of("emotion"))),
                new HarnessAgentBuilder());
        capability.remember(record("state-emotion"));

        assertThat(capability.statesOf("emotion"))
                .as("可见维度必须正常返回")
                .hasSize(1);
        assertThat(capability.statesOf("trust"))
                .as("不可见维度必须返回空 —— 角色可见性是配置决定的边界，不能靠调用方自觉过滤")
                .isEmpty();
    }

    @Test
    @DisplayName("能力 未配置可见维度时全部维度可见")
    void unspecifiedVisibleDimensionsMeansAllVisible() {
        MindStateCapability capability = new MindStateCapability(
                new MindStateRegistry(), new InMemoryMindStateAdapter(SCOPE_RESOLVER));
        capability.onAssemblyStart();
        capability.apply(contextWith(Map.of()), new HarnessAgentBuilder());
        capability.remember(record("state-emotion"));

        assertThat(capability.statesOf("emotion"))
                .as("未配置可见维度时全部可见")
                .hasSize(1);
        assertThat(capability.visibleDimensions())
                .as("未配置时可见维度集合为空 —— 空集合表示「全部可见」而非「什么都不可见」")
                .isEmpty();
    }

    /**
     * 构造一个带指定配置的能力上下文。
     *
     * @param config 能力配置
     * @return 能力上下文
     */
    private static CapabilityContext contextWith(Map<String, Object> config) {
        AgentSpec spec = new AgentSpec(
                "v1",
                "Agent",
                new Metadata("test-agent", "1.0.0", "测试用定义", "test"),
                null,
                "",
                List.of(new CapabilitySpec(MindStateCapability.CAPABILITY_ID, config)),
                List.of());
        return new SimpleContext(spec);
    }

    /**
     * 极简的能力上下文实现 —— 只提供本测试需要的部分。
     */
    private static final class SimpleContext implements CapabilityContext {

        /** 定义。 */
        private final AgentSpec spec;

        /** 片段收集列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        /**
         * 构造上下文。
         *
         * @param spec 定义
         */
        private SimpleContext(AgentSpec spec) {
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
                // 本测试不关心审计。
            };
        }

        @Override
        public AssemblySnapshotStore snapshotStore() {
            return AssemblySnapshotStore.noop();
        }

        @Override
        public void contributePrompt(PromptPriority priority, String content) {
            if (content != null && !content.isBlank()) {
                fragments.add(new PromptFragment(priority, content));
            }
        }

        @Override
        public List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        @Override
        public CapabilityContext child(String childCapabilityId) {
            return this;
        }
    }
}
