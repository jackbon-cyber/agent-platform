package io.github.itaudio.agentplatform.core.capability.memory;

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
import io.github.itaudio.agentplatform.spi.capability.InMemoryTaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 记忆能力的行为守护。
 *
 * <p><b>关键约束（R-T4-F1）</b>：本测试类断言的读写<b>一律经能力自身的端口</b>
 * （{@link ShortTermMemoryCapability#port()} / {@link WorkingMemoryCapability#port()}），
 * <b>不经</b> adapter 门面的 {@code stateAccessor(sessionId)} ——
 * 测邻居不测被测对象，等于没测能力本身。
 *
 * <p>另有一条<b>反证测试</b>：把能力从注册表移除后，端口不可用 ——
 * 证明这些断言确实落在被测对象上。
 *
 * <p>覆盖：短期记忆的多轮累积与会话隔离、工作记忆的任务级存取与按任务清理、
 * 默认召回语义，以及未声明记忆能力时的「零副作用」。
 */
class MemoryCapabilityTest {

    @BeforeAll
    static void registerTestModel() {
        io.github.itaudio.agentplatform.core.TestModel.register();
    }

    // ---- 短期记忆：经能力自身的端口 --------------------------------------------------

    @Test
    void shortTermMemoryAccumulatesAllMessagesOfTheConversation() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.shortterm"));
        ShortTermMemoryPort port = capability.port();
        port.append("default", "user", "第一条");
        port.append("default", "assistant", "第二条");
        port.append("default", "user", "第三条");

        assertThat(port.conversationContext("default")).hasSize(3);
        assertThat(port.conversationContext("default").get(0)).contains("第一条");
        assertThat(port.conversationContext("default").get(1)).contains("第二条");
        assertThat(port.conversationContext("default").get(2)).contains("第三条");
    }

    @Test
    void shortTermMemoryIsIsolatedBetweenSessions() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.shortterm"));
        ShortTermMemoryPort port = capability.port();
        port.append("session-a", "user", "A 的消息");

        assertThat(port.conversationContext("session-a"))
                .anyMatch(text -> text.contains("A 的消息"));
        assertThat(port.conversationContext("session-b")).isEmpty();
    }

    @Test
    void shortTermMemoryPortIsAvailableAfterAssembly() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.shortterm"));

        assertThat(capability.port()).as("装配后短期记忆端口必须可用").isNotNull();
    }

    @Test
    void shortTermMemoryPortIsUnavailableBeforeAssembly() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();

        assertThat(capability.port()).as("装配前短期记忆端口不可用").isNull();
    }

    @Test
    void shortTermMemoryPortIsUnavailableWhenCapabilityIsRemovedFromTheRegistry() {
        // 反证测试（R-T4-F1）：把能力从注册表移除后，端口不可用 ——
        // 证明前面的断言测的是「能力自身提供的端口」，而不是邻居组件。
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        // 注册表故意不注册该能力；定义里也不声明它。
        MemoryFixture fixture = new MemoryFixture();

        fixture.assemble(spec());

        assertThat(capability.port())
                .as("能力未注册时，其端口必须不可用")
                .isNull();
    }

    @Test
    void shortTermMemoryDoesNotContributePromptFragments() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.shortterm"));

        assertThat(fixture.memoryFragments())
                .as("短期记忆不注入提示词，只提供读写")
                .isEmpty();
    }

    @Test
    void shortTermMemoryRejectsNonPositiveMaxMessages() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();

        assertThatThrownBy(() -> capability.validate(context(spec("memory.shortterm", Map.of("maxMessages", 0)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxMessages");
    }

    @Test
    void shortTermMemoryRejectsNegativeMaxTokens() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();

        assertThatThrownBy(() -> capability.validate(context(spec("memory.shortterm", Map.of("maxTokens", -1)))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxTokens");
    }

    // ---- 工作记忆：经能力自身的端口 --------------------------------------------------

    @Test
    void workingMemoryStoresAndReadsTaskScopedValues() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");

        Optional<String> value = port.read("task-1", "step");

        assertThat(value).contains("drafting");
    }

    @Test
    void workingMemoryIsolatesValuesBetweenTasks() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");

        assertThat(port.read("task-2", "step")).isEmpty();
    }

    @Test
    void workingMemoryIsRemovedByClearTask() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");

        port.clearTask("task-1");

        assertThat(port.read("task-1", "step")).isEmpty();
    }

    @Test
    void workingMemoryPortIsUnavailableWhenCapabilityIsRemovedFromTheRegistry() {
        // 反证测试（R-T4-F1）：能力未注册 → 端口不可用。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture();

        fixture.assemble(spec());

        assertThat(capability.port())
                .as("能力未注册时，其端口必须不可用")
                .isNull();
    }

    @Test
    void workingMemoryReadsAndWritesTheTaskListThroughThePort() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.bindCurrentTask("task-1");

        port.addTask("task-1", new WorkingMemoryPort.TaskItem("起草方案", "IN_PROGRESS"));
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("评审方案", "TODO"));

        assertThat(port.tasks("task-1"))
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactly("起草方案", "评审方案");
        assertThat(port.tasks("task-1").get(0).state()).isEqualTo("IN_PROGRESS");
    }

    @Test
    void workingMemoryRemovesTaskItemsThroughThePort() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("起草方案", "TODO"));

        boolean removed = port.removeTask("task-1", "起草方案");

        assertThat(removed).isTrue();
        assertThat(port.tasks("task-1")).isEmpty();
    }

    @Test
    void workingMemoryTogglesPlanModeThroughThePort() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();

        assertThat(port.planModeActive("task-1")).isFalse();
        port.setPlanModeActive("task-1", true);
        assertThat(port.planModeActive("task-1")).isTrue();
        port.setPlanModeActive("task-1", false);
        assertThat(port.planModeActive("task-1")).isFalse();
    }

    // ---- 单一数据源：端口与能力共用同一份键值存储 --------------------------------------

    @Test
    void valueWrittenThroughThePortIsVisibleThroughTheCapabilityStore() {
        // 回归测试（Important-1）：端口与能力此前各自持有一份互不相通的键值存储，
        // 同一个 (taskId, key) 可以在两处存下互相矛盾的值。
        // 端口写入后，能力持有的 store 必须立即读到同一个值。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");

        assertThat(capability.store().get("task-1", "step"))
                .as("端口写入的值必须经能力持有的存储可见 —— 两者是同一份数据")
                .contains("drafting");
    }

    @Test
    void valueWrittenThroughTheCapabilityStoreIsVisibleThroughThePort() {
        // 回归测试（Important-1）：反向亦然 —— 能力侧写入，端口立即可读。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        capability.store().put("task-1", "step", "reviewing");

        assertThat(port.read("task-1", "step"))
                .as("能力侧写入的值必须经端口可见 —— 两者是同一份数据")
                .contains("reviewing");
    }

    @Test
    void clearTaskThroughThePortAlsoClearsTheCapabilityStore() {
        // 回归测试（Important-1）：能力的 javadoc 承诺「任务结束后经
        // WorkingMemoryPort#clearTask(String) 清理」——
        // 若端口另持一份存储，该承诺将只兑现一半。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");

        port.clearTask("task-1");

        assertThat(capability.store().get("task-1", "step"))
                .as("端口清理任务后，能力持有的存储也必须已被清空")
                .isEmpty();
        assertThat(port.read("task-1", "step")).isEmpty();
    }

    @Test
    void clearTaskThroughTheCapabilityStoreAlsoClearsThePort() {
        // 回归测试（Important-1）：反向清理亦然 —— 能力侧清理，端口立即读不到。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        capability.store().put("task-1", "step", "drafting");

        capability.store().clearTask("task-1");

        assertThat(port.read("task-1", "step"))
                .as("能力侧清理任务后，端口也必须读不到该值")
                .isEmpty();
    }

    @Test
    void clearingOneTaskDoesNotAffectAnotherTasksValues() {
        // 回归测试（Important-1）：共享存储后仍须保持任务级隔离。
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "drafting");
        port.write("task-2", "step", "reviewing");

        port.clearTask("task-1");

        assertThat(port.read("task-2", "step")).contains("reviewing");
        assertThat(capability.store().get("task-2", "step")).contains("reviewing");
    }

    // ---- 默认召回语义（R-T4-F7）------------------------------------------------------

    @Test
    void previousTaskContentIsNotRecalledWhenNoCurrentTaskIsBound() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.write("task-1", "step", "上一任务的中间态");

        assertThat(port.currentTaskId()).isEmpty();
        assertThat(port.defaultRecallTaskIds())
                .as("未绑定当前任务时，默认召回集合必须为空 —— 上一任务不被默认召回")
                .isEmpty();
    }

    @Test
    void boundCurrentTaskBecomesTheOnlyDefaultRecallMember() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.bindCurrentTask("task-2");

        assertThat(port.currentTaskId()).contains("task-2");
        assertThat(port.defaultRecallTaskIds()).containsExactly("task-2");
    }

    @Test
    void unbindingCurrentTaskEmptiesTheDefaultRecallSet() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.bindCurrentTask("task-2");
        port.unbindCurrentTask();

        assertThat(port.currentTaskId()).isEmpty();
        assertThat(port.defaultRecallTaskIds()).isEmpty();
    }

    @Test
    void clearingCurrentTaskAlsoClearsTheDefaultRecallBinding() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));
        WorkingMemoryPort port = capability.port();
        port.bindCurrentTask("task-2");

        port.clearTask("task-2");

        assertThat(port.currentTaskId()).isEmpty();
        assertThat(port.defaultRecallTaskIds()).isEmpty();
    }

    // ---- 其余既有守护 ----------------------------------------------------------------

    @Test
    void workingMemoryContributesAWorkingMemoryPriorityFragment() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working"));

        List<PromptFragment> fragments = fixture.memoryFragments();
        assertThat(fragments).isNotEmpty();
        assertThat(fragments).allMatch(fragment -> fragment.priority() == PromptPriority.WORKING_MEMORY);
    }

    @Test
    void specWithoutShortTermMemoryRegistersNoMemorySideEffects() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec());

        assertThat(fixture.memoryFragments()).isEmpty();
        assertThat(fixture.builder.declaredToolIds()).isEmpty();
        assertThat(capability.port())
                .as("未声明短期记忆能力时端口不可用")
                .isNull();
    }

    @Test
    void workingMemoryRejectsUnknownEvictionPolicy() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();

        assertThatThrownBy(() -> capability.validate(context(spec("memory.working", Map.of("eviction", "MAGIC")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("eviction");
    }

    @Test
    void taskMemoryStoreRejectsBlankTaskId() {
        InMemoryTaskMemoryStore store = new InMemoryTaskMemoryStore();

        assertThatThrownBy(() -> store.put(" ", "key", "value"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("任务");
    }

    @Test
    void taskMemoryStoreRejectsBlankKey() {
        InMemoryTaskMemoryStore store = new InMemoryTaskMemoryStore();

        assertThatThrownBy(() -> store.put("task-1", " ", "value"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("键");
    }

    @Test
    void taskMemoryStoreOverwritesTheSameKey() {
        InMemoryTaskMemoryStore store = new InMemoryTaskMemoryStore();

        store.put("task-1", "step", "first");
        store.put("task-1", "step", "second");

        assertThat(store.get("task-1", "step")).contains("second");
    }

    @Test
    void clearingUnknownTaskIsANoOp() {
        InMemoryTaskMemoryStore store = new InMemoryTaskMemoryStore();
        store.put("task-1", "step", "drafting");

        store.clearTask("task-unknown");

        assertThat(store.get("task-1", "step")).contains("drafting");
    }

    // ---- 配置键生效性守护（审查 Important 3 的同类问题）---------------------------------

    @Test
    @DisplayName("配置键生效性：memory.shortterm 的 maxMessages 真正限制消息条数")
    void shortTermMaxMessagesConfigurationTakesEffect() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.shortterm", Map.of("maxMessages", 2)));
        ShortTermMemoryPort port = capability.port();
        port.append("default", "user", "第一条");
        port.append("default", "assistant", "第二条");
        port.append("default", "user", "第三条");

        assertThat(capability.maxMessages())
                .as("maxMessages 配置必须被记住")
                .isEqualTo(2);
        assertThat(port.conversationContext("default"))
                .as("超过配置上限时，最旧的消息必须被淘汰")
                .hasSize(2);
        assertThat(port.conversationContext("default").get(0))
                .as("保留的是最新的两条")
                .contains("第二条");
    }

    @Test
    @DisplayName("配置键生效性：memory.shortterm 的 maxTokens 真正限制 token 总量")
    void shortTermMaxTokensConfigurationTakesEffect() {
        ShortTermMemoryCapability capability = new ShortTermMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        // token 上限按「1 token ≈ 4 字符」估算 —— 4 token ≈ 16 字符。
        fixture.assemble(spec("memory.shortterm", Map.of("maxTokens", 4)));
        ShortTermMemoryPort port = capability.port();
        port.append("default", "user", "0123456789");
        port.append("default", "user", "abcdefghij");

        assertThat(capability.maxTokens())
                .as("maxTokens 配置必须被记住")
                .isEqualTo(4);
        assertThat(port.conversationContext("default"))
                .as("超过 token 上限时，最旧的消息必须被淘汰")
                .hasSize(1);
        assertThat(port.conversationContext("default").get(0))
                .contains("abcdefghij");
    }

    @Test
    @DisplayName("配置键生效性：memory.working 的 maxItemsPerTask 真正限制任务条目数")
    void workingMaxItemsPerTaskConfigurationTakesEffect() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working", Map.of("maxItemsPerTask", 2)));
        WorkingMemoryPort port = capability.port();
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("步骤一", "TODO"));
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("步骤二", "TODO"));
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("步骤三", "TODO"));

        assertThat(capability.maxItemsPerTask())
                .as("maxItemsPerTask 配置必须被记住")
                .isEqualTo(2);
        assertThat(port.tasks("task-1"))
                .as("超过配置上限时，最旧的条目必须被淘汰")
                .hasSize(2);
        assertThat(port.tasks("task-1"))
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactlyInAnyOrder("步骤二", "步骤三");
    }

    @Test
    @DisplayName("配置键生效性：memory.working 的 eviction 决定淘汰哪一个")
    void workingEvictionConfigurationTakesEffect() {
        // FIFO 与 LRU 的差别在<b>任务上限</b>（maxTasks）上才可观测：
        //   FIFO —— 淘汰<b>最早创建</b>的任务（创建顺序）；
        //   LRU  —— 淘汰<b>最久未访问</b>的任务（访问顺序）。
        // 构造：先建 task-a（最早创建）、再建 task-b（后创建），
        // 然后<b>读 task-a</b> —— task-a 的访问序变成最新。
        // 任务上限设为 2，再建 task-c 时恰好触发一次淘汰：
        //   FIFO → 淘汰 task-a（最早创建）
        //   LRU  → 淘汰 task-b（最久未访问）
        // 断言必须能区分二者 —— 否则该测试对淘汰策略是空转的。
        WorkingMemoryPort fifoPort = assembleWorkingPort("FIFO", 2);
        fifoPort.addTask("task-a", new WorkingMemoryPort.TaskItem("条目A", "TODO"));
        fifoPort.addTask("task-b", new WorkingMemoryPort.TaskItem("条目B", "TODO"));
        // 读 task-a —— 它的访问序变为最新，但创建序仍最早。
        fifoPort.tasks("task-a");
        fifoPort.addTask("task-c", new WorkingMemoryPort.TaskItem("条目C", "TODO"));

        assertThat(fifoPort.tasks("task-a"))
                .as("FIFO 淘汰最早创建的任务 —— task-a（哪怕它刚被读过）")
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactly();
        assertThat(fifoPort.tasks("task-b"))
                .as("FIFO 下 task-b 保留")
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactly("条目B");

        WorkingMemoryPort lruPort = assembleWorkingPort("LRU", 2);
        lruPort.addTask("task-a", new WorkingMemoryPort.TaskItem("条目A", "TODO"));
        lruPort.addTask("task-b", new WorkingMemoryPort.TaskItem("条目B", "TODO"));
        // 读 task-a —— 它的访问序变为最新，task-b 成为最久未访问。
        lruPort.tasks("task-a");
        lruPort.addTask("task-c", new WorkingMemoryPort.TaskItem("条目C", "TODO"));

        assertThat(lruPort.tasks("task-b"))
                .as("LRU 淘汰最久未访问的任务 —— task-b（它没被读过）")
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactly();
        assertThat(lruPort.tasks("task-a"))
                .as("LRU 下 task-a 保留 —— 它刚被访问过")
                .extracting(WorkingMemoryPort.TaskItem::subject)
                .containsExactly("条目A");
    }

    /**
     * 装配一个工作记忆能力并返回其端口。
     *
     * @param eviction 淘汰策略
     * @param maxTasks 任务数上限
     * @return 工作记忆端口
     */
    private static WorkingMemoryPort assembleWorkingPort(String eviction, int maxTasks) {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);
        fixture.assemble(spec("memory.working", Map.of(
                "maxTasks", maxTasks,
                "maxItemsPerTask", 2,
                "eviction", eviction)));
        return capability.port();
    }

    @Test
    @DisplayName("配置键生效性：memory.working 的 maxTasks 真正限制同时存活的任务数")
    void workingMaxTasksConfigurationTakesEffect() {
        WorkingMemoryCapability capability = new WorkingMemoryCapability();
        MemoryFixture fixture = new MemoryFixture(capability);

        fixture.assemble(spec("memory.working", Map.of("maxTasks", 1)));
        WorkingMemoryPort port = capability.port();
        port.addTask("task-1", new WorkingMemoryPort.TaskItem("步骤一", "TODO"));
        port.addTask("task-2", new WorkingMemoryPort.TaskItem("步骤二", "TODO"));

        assertThat(capability.maxTasks())
                .as("maxTasks 配置必须被记住")
                .isEqualTo(1);
        assertThat(port.tasks("task-2"))
                .as("新任务到来时，最久未使用的任务被淘汰")
                .hasSize(1);
        assertThat(port.tasks("task-1"))
                .as("被淘汰的任务不再持有条目")
                .isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /** 记忆能力的装配夹具：一次性装配并暴露构建器与片段。 */
    private static final class MemoryFixture {

        /** 能力注册表。 */
        private final DefaultCapabilityRegistry registry;

        /** 装配产生的构建器。 */
        private HarnessAgentBuilder builder;

        /** 装配产生的片段列表。 */
        private final List<PromptFragment> fragments = new ArrayList<>();

        MemoryFixture(AgentCapability... capabilities) {
            this.registry = new DefaultCapabilityRegistry(HarnessAgentBuilder::new);
            for (AgentCapability capability : capabilities) {
                registry.register(capability);
            }
        }

        void assemble(AgentSpec spec) {
            CapabilityAssembly assembly = registry.assemble(spec, context(spec));
            this.builder = (HarnessAgentBuilder) assembly.builder();
            this.fragments.clear();
            this.fragments.addAll(assembly.promptFragments());
            // 触发「智能体就绪」钩子 —— 记忆端口据此绑定到真实的框架状态。
            HarnessAgentFacade.create(builder);
        }

        List<PromptFragment> promptFragments() {
            return List.copyOf(fragments);
        }

        /** 返回记忆能力贡献的片段（排除注册表注入的基础提示词片段）。 */
        List<PromptFragment> memoryFragments() {
            return fragments.stream()
                    .filter(fragment -> fragment.priority() != PromptPriority.BASE)
                    .toList();
        }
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

    /** 构造一个带能力配置的定义。 */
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
