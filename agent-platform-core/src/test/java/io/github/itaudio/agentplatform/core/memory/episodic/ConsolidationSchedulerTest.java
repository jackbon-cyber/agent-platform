package io.github.itaudio.agentplatform.core.memory.episodic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.capability.memory.EpisodicMemoryCapability;
import io.github.itaudio.agentplatform.spi.audit.AssemblySnapshotStore;
import io.github.itaudio.agentplatform.spi.capability.CapabilityAudit;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.InMemoryEpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.prompt.PromptFragment;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 定期归并调度的行为守护（tasks.md 5.3 的「定期」二字）。
 *
 * <p><b>本测试类防的是哪类缺陷</b>：归并逻辑本身早已实现且正确，
 * 但若只有「手工调用 {@code consolidate()} 才会归并」，
 * 契约里的「叠加时间衰减与<b>定期</b>归并」就只剩「时间衰减」兑现了 ——
 * 而这类缺口<b>不会让任何测试失败</b>：手工调用的测试照样全绿。
 *
 * <p><b>因此本测试的核心断言是「周期到达 → 归并自动发生」</b>，
 * 而不是「调用 consolidate 后结果正确」：
 * 后者已有的测试覆盖，前者才是本轮补的缺口。
 *
 * <p><b>测试用真实线程 + 短周期</b>：注入可控的调度触发器会让测试
 * 验证的是「我自己写的假触发器」而不是「调度真的按周期发生了」。
 * 这里用真实 {@link java.util.concurrent.ScheduledExecutorService}
 * 与毫秒级周期，断言在超时窗口内观察到自动归并。
 */
class ConsolidationSchedulerTest {

    /** 等待自动归并发生的最长毫秒数 —— 远大于测试周期，留足调度抖动余量。 */
    private static final long AWAIT_TIMEOUT_MILLIS = 5_000L;

    /** 测试周期（毫秒）。 */
    private static final long TEST_INTERVAL_MILLIS = 100L;

    /** 基准时刻。 */
    private static final Instant BASE = Instant.parse("2026-11-10T00:00:00Z");

    @Test
    @DisplayName("5.3 周期到达 → 归并自动发生（不是靠手工调用 consolidate）")
    void consolidationHappensAutomaticallyWhenThePeriodArrives() throws InterruptedException {
        InMemoryEpisodicStore store = new InMemoryEpisodicStore(scopeOf("alice"));
        store.append("项目 Alpha 进展顺利");
        store.append("项目 Alpha 进展顺利");
        ConsolidationService consolidation = new ConsolidationService();

        AtomicInteger invocations = new AtomicInteger(0);
        CountDownLatch latch = new CountDownLatch(1);
        List<String> audits = new CopyOnWriteArrayList<>();

        try (ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                    invocations.incrementAndGet();
                    consolidation.consolidateInStore(store);
                    latch.countDown();
                },
                (action, detail) -> audits.add(action),
                Duration.ofMillis(TEST_INTERVAL_MILLIS))) {

            scheduler.start();

            assertThat(latch.await(AWAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                    .as("周期到达后归并必须自动发生 —— 不依赖任何人手工调用 consolidate()")
                    .isTrue();
        }

        assertThat(invocations.get()).isGreaterThanOrEqualTo(1);
        assertThat(store.all())
                .as("自动归并后，相近重复的情景应合并为一条")
                .hasSize(1);
        assertThat(store.all().get(0).content())
                .as("合并结果保留全部原始内容")
                .contains("项目 Alpha 进展顺利");
        assertThat(audits)
                .as("每个归并周期都应留下审计记录")
                .isNotEmpty();
    }

    @Test
    @DisplayName("5.3 归并失败不得让调度线程挂掉 —— 下一个周期照常执行")
    void consolidationFailureDoesNotKillTheSchedulerThread() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger(0);
        CountDownLatch succeeded = new CountDownLatch(1);
        List<String> audits = new CopyOnWriteArrayList<>();

        try (ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                    int attempt = attempts.incrementAndGet();
                    if (attempt == 1) {
                        // 第一次周期抛异常 —— 模拟存储层偶发故障。
                        throw new IllegalStateException("存储层偶发故障");
                    }
                    succeeded.countDown();
                },
                (action, detail) -> audits.add(action),
                Duration.ofMillis(TEST_INTERVAL_MILLIS))) {

            scheduler.start();

            assertThat(succeeded.await(AWAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                    .as("一次失败后调度线程必须继续跑后续周期 —— "
                            + "scheduleAtFixedRate 的任务抛未捕获异常会导致后续周期全部不再执行")
                    .isTrue();
        }

        assertThat(attempts.get()).isGreaterThanOrEqualTo(2);
        assertThat(audits)
                .as("失败必须留下可观测的审计记录，不能静默")
                .anyMatch(detail -> detail.contains(ConsolidationScheduler.AUDIT_FAILURE_ACTION));
    }

    @Test
    @DisplayName("5.3 归并失败时审计动作标识必须是失败动作 —— 不得记成成功")
    void consolidationFailureIsAuditedWithTheFailureAction() throws InterruptedException {
        // 这是「反证」：守护必须能区分成功与失败。
        // 若失败被记成成功动作，运维看到的就是一片「归并正常」——
        // 失败信息混在明细里，等于没有留痕。
        AtomicInteger attempts = new AtomicInteger(0);
        CountDownLatch failed = new CountDownLatch(1);
        CountDownLatch succeeded = new CountDownLatch(1);
        List<String> actions = new CopyOnWriteArrayList<>();
        List<String> details = new CopyOnWriteArrayList<>();

        try (ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                    int attempt = attempts.incrementAndGet();
                    if (attempt == 1) {
                        failed.countDown();
                        throw new IllegalStateException("存储层偶发故障");
                    }
                    succeeded.countDown();
                },
                (action, detail) -> {
                    // 按周期序号配对 —— 断言只针对失败的那个周期，
                    // 否则后续成功周期会把断言冲淡。
                    actions.add(attempts.get() + "|" + action);
                    details.add(detail);
                },
                Duration.ofMillis(TEST_INTERVAL_MILLIS))) {

            scheduler.start();

            assertThat(failed.await(AWAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
            assertThat(succeeded.await(AWAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
        }

        assertThat(actions)
                .as("失败周期的审计动作标识必须是 AUDIT_FAILURE_ACTION —— "
                        + "记成成功动作会让运维无法区分成功与失败")
                .anyMatch(action -> action.endsWith(ConsolidationScheduler.AUDIT_FAILURE_ACTION));
        assertThat(actions)
                .as("失败周期不得被记成成功动作")
                .noneMatch(action -> action.startsWith("1|")
                        && action.endsWith(ConsolidationScheduler.AUDIT_ACTION));
        assertThat(details)
                .as("失败明细必须保留可定位的信息")
                .anyMatch(detail -> detail.contains("存储层偶发故障"));
    }

    @Test
    @DisplayName("5.3 归并成功时审计动作标识必须是成功动作")
    void consolidationSuccessIsAuditedWithTheSuccessAction() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger(0);
        CountDownLatch succeeded = new CountDownLatch(1);
        List<String> actions = new CopyOnWriteArrayList<>();

        try (ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                    attempts.incrementAndGet();
                    succeeded.countDown();
                },
                (action, detail) -> actions.add(action),
                Duration.ofMillis(TEST_INTERVAL_MILLIS))) {

            scheduler.start();

            assertThat(succeeded.await(AWAIT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)).isTrue();
        }

        assertThat(actions)
                .as("成功周期的审计动作标识必须是 AUDIT_ACTION")
                .contains(ConsolidationScheduler.AUDIT_ACTION);
        assertThat(actions)
                .as("成功周期不得被记成失败动作")
                .doesNotContain(ConsolidationScheduler.AUDIT_FAILURE_ACTION);
    }
    @Test
    @DisplayName("5.3 调度器默认不启动 —— 未显式启用时不产生后台线程")
    void schedulerIsNotStartedByDefault() {
        List<String> audits = new CopyOnWriteArrayList<>();
        ConsolidationScheduler scheduler =
                new ConsolidationScheduler(() -> {
                }, (action, detail) -> audits.add(action), Duration.ofMillis(TEST_INTERVAL_MILLIS));

        assertThat(scheduler.started())
                .as("构造调度器不等于启动调度 —— 隐式后台任务会在测试与生产里制造不确定性")
                .isFalse();

        scheduler.close();
    }

    @Test
    @DisplayName("5.3 关闭调度器后线程终止 —— 不泄漏线程")
    void closingTheSchedulerStopsTheBackgroundThread() {
        List<String> audits = new CopyOnWriteArrayList<>();
        ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                }, (action, detail) -> audits.add(action), Duration.ofMillis(TEST_INTERVAL_MILLIS));

        scheduler.start();
        assertThat(scheduler.started()).isTrue();

        scheduler.close();

        assertThat(scheduler.started()).isFalse();
        int remaining = countSchedulerThreads();
        assertThat(remaining)
                .as("关闭后不得残留归并调度线程")
                .isZero();
    }

    @Test
    @DisplayName("5.3 关闭是幂等的 —— 重复关闭无副作用")
    void closingTwiceIsHarmless() {
        List<String> audits = new CopyOnWriteArrayList<>();
        ConsolidationScheduler scheduler = new ConsolidationScheduler(
                () -> {
                }, (action, detail) -> audits.add(action), Duration.ofMillis(TEST_INTERVAL_MILLIS));
        scheduler.start();

        scheduler.close();
        scheduler.close();

        assertThat(countSchedulerThreads()).isZero();
    }

    @Test
    @DisplayName("5.3 参数非法时立即拒绝")
    void rejectsInvalidArguments() {
        List<String> audits = new CopyOnWriteArrayList<>();

        assertThatThrownBy(() -> new ConsolidationScheduler(null, (action, detail) -> {
        }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConsolidationScheduler(() -> {
        }, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConsolidationScheduler(() -> {
        }, (action, detail) -> audits.add(action), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ConsolidationScheduler(() -> {
        }, (action, detail) -> audits.add(action), Duration.ofMinutes(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- 能力侧接线：配置必须真生效（R-T5-5） ---------------------------------------------

    @Test
    @DisplayName("5.3 能力未开启定期归并时不产生调度器（默认关闭）")
    void capabilityDoesNotScheduleByDefault() {
        EpisodicMemoryCapability capability = newCapability();
        try {
            capability.apply(context(spec("memory.episodic", Map.of())), null);

            assertThat(capability.consolidationScheduled())
                    .as("默认不得产生后台线程 —— 装配不该引入隐式的周期性行为")
                    .isFalse();
        } finally {
            capability.close();
        }
    }

    @Test
    @DisplayName("5.3 能力开启定期归并后调度器真实启动，且周期取自配置")
    void capabilityStartsTheSchedulerWithTheConfiguredInterval() {
        EpisodicMemoryCapability capability = newCapability();
        try {
            capability.apply(
                    context(spec("memory.episodic", Map.of(
                            "consolidationEnabled", true,
                            "consolidationIntervalMinutes", 1))),
                    null);

            assertThat(capability.consolidationScheduled())
                    .as("配置开启后必须真的启动调度 —— 配置键不得「登记了却从不生效」")
                    .isTrue();
            assertThat(capability.consolidationInterval())
                    .as("周期必须取自配置值")
                    .isEqualTo(Duration.ofMinutes(1));
        } finally {
            capability.close();
        }
    }

    @Test
    @DisplayName("5.3 能力关闭后调度器终止 —— 生命周期随装配结束而终止")
    void closingTheCapabilityStopsTheScheduler() {
        EpisodicMemoryCapability capability = newCapability();
        capability.apply(
                context(spec("memory.episodic", Map.of(
                        "consolidationEnabled", true,
                        "consolidationIntervalMinutes", 1))),
                null);
        assertThat(capability.consolidationScheduled()).isTrue();

        capability.close();

        assertThat(capability.consolidationScheduled()).isFalse();
    }

    @Test
    @DisplayName("5.3 归并周期配置非法时装配期拒绝")
    void invalidConsolidationIntervalIsRejectedAtAssemblyTime() {
        EpisodicMemoryCapability capability = newCapability();
        try {
            assertThatThrownBy(() -> capability.validate(
                    context(spec("memory.episodic", Map.of("consolidationIntervalMinutes", 0)))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("consolidationIntervalMinutes");
        } finally {
            capability.close();
        }
    }

    @Test
    @DisplayName("5.3 能力侧接线：归并失败的审计动作必须是失败动作 —— 不得硬编码成功动作")
    void capabilityAuditsConsolidationFailureWithTheFailureAction() throws Exception {
        // 这是缺陷的实际发生点：能力把调度器的审计出口接到 context.audit()，
        // 若在 lambda 里硬编码 AUDIT_ACTION，失败就永远记成成功。
        List<String> actions = new CopyOnWriteArrayList<>();
        EpisodicMemoryCapability capability = newCapabilityWithFailingStore();
        try {
            capability.apply(
                    auditingContext(
                            spec("memory.episodic", Map.of(
                                    "consolidationEnabled", true,
                                    "consolidationIntervalMinutes", 1)),
                            actions),
                    null);

            // 归并周期为 1 分钟 —— 直接驱动一次周期以触发失败路径。
            invokeConsolidationCycle(capability);

            assertThat(actions)
                    .as("能力侧的归并失败必须记为 AUDIT_FAILURE_ACTION —— "
                            + "硬编码成功动作会让运维看不到失败")
                    .contains(ConsolidationScheduler.AUDIT_FAILURE_ACTION);
            assertThat(actions)
                    .as("失败周期不得被记成成功动作")
                    .doesNotContain(ConsolidationScheduler.AUDIT_ACTION);
        } finally {
            capability.close();
        }
    }

    // ---- 辅助 ---------------------------------------------------------------------------

    /** 创建一个情景记忆能力实例。 */
    private static EpisodicMemoryCapability newCapability() {
        return new EpisodicMemoryCapability(
                new InMemoryEpisodicStore(scopeOf("alice")),
                new DecayPolicy(Duration.ofHours(72), 0.1d),
                new ConsolidationService(),
                Clock.fixed(BASE, java.time.ZoneOffset.UTC));
    }

    /**
     * 创建一个使用「必定失败存储」的情景记忆能力实例。
     *
     * @return 能力实例
     */
    private static EpisodicMemoryCapability newCapabilityWithFailingStore() {
        return new EpisodicMemoryCapability(
                new FailingEpisodicStore(),
                new DecayPolicy(Duration.ofHours(72), 0.1d),
                new ConsolidationService(),
                Clock.fixed(BASE, java.time.ZoneOffset.UTC));
    }

    /**
     * 触发能力内部调度器的一个归并周期。
     *
     * <p><b>为什么用反射</b>：归并周期以<b>分钟</b>为单位，
     * 等一个真实周期会让测试耗时不可接受；
     * 而「周期到达」这件事已由调度器自身的测试覆盖，
     * 这里要守的是<b>能力把动作标识透传到 context.audit()</b> 这一段接线。
     *
     * @param capability 能力实例
     * @throws Exception 反射失败时抛出
     */
    private static void invokeConsolidationCycle(EpisodicMemoryCapability capability) throws Exception {
        java.lang.reflect.Field schedulerField =
                EpisodicMemoryCapability.class.getDeclaredField("scheduler");
        schedulerField.setAccessible(true);
        Object scheduler = schedulerField.get(capability);
        if (scheduler == null) {
            throw new IllegalStateException("能力未启动调度器，无法触发归并周期");
        }
        java.lang.reflect.Method runCycleSafely =
                ConsolidationScheduler.class.getDeclaredMethod("runCycleSafely");
        runCycleSafely.setAccessible(true);
        runCycleSafely.invoke(scheduler);
    }

    /**
     * 必定失败的情景存储 —— 用于触发归并失败路径。
     *
     * <p><b>失败点选在 {@code all()}</b>：归并流程第一步就是读出全部活跃情景，
     * 这里抛出即让整条归并链路失败，与「存储层偶发故障」的真实形态一致。
     */
    private static final class FailingEpisodicStore
            implements io.github.itaudio.agentplatform.spi.memory.EpisodicStore {

        @Override
        public Episode append(String content) {
            throw new IllegalStateException("存储层故障");
        }

        @Override
        public Episode append(String content, double weight) {
            throw new IllegalStateException("存储层故障");
        }

        @Override
        public List<Episode> recall(String query, int topK) {
            throw new IllegalStateException("存储层故障");
        }

        @Override
        public List<Episode> all() {
            throw new IllegalStateException("存储层故障");
        }

        @Override
        public List<Episode> archived(int topK) {
            throw new IllegalStateException("存储层故障");
        }

        @Override
        public boolean archive(String id) {
            throw new IllegalStateException("存储层故障");
        }
    }

    /** 构造一个固定作用域的解析器。 */
    private static ScopeResolver scopeOf(String ownerKey) {
        return () -> new MemoryScope("tenant-1", ownerKey);
    }

    /** 统计当前还活着的归并调度线程数。 */
    private static int countSchedulerThreads() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive()
                    && thread.getName().startsWith(ConsolidationScheduler.THREAD_NAME_PREFIX)) {
                count++;
            }
        }
        return count;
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
        return new Context(spec, null, new ArrayList<>());
    }

    /**
     * 构造一个会记录审计动作的根上下文 —— 用于验证能力侧的审计接线。
     *
     * @param spec    定义
     * @param actions 审计动作收集器
     * @return 根上下文
     */
    private static CapabilityContext auditingContext(AgentSpec spec, List<String> actions) {
        return new Context(spec, null, new ArrayList<>(), actions);
    }

    /** 测试用的上下文实现。 */
    private static final class Context implements CapabilityContext {

        private final AgentSpec spec;
        private final String capabilityId;
        private final List<PromptFragment> shared;

        /** 审计动作收集器；{@code null} 表示不记录。 */
        private final List<String> actions;

        Context(AgentSpec spec, String capabilityId, List<PromptFragment> shared) {
            this(spec, capabilityId, shared, null);
        }

        Context(
                AgentSpec spec,
                String capabilityId,
                List<PromptFragment> shared,
                List<String> actions) {
            this.spec = spec;
            this.capabilityId = capabilityId;
            this.shared = shared;
            this.actions = actions;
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
                if (actions != null) {
                    actions.add(action);
                }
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
