package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.capability.InMemoryTaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.TaskMemoryStore;
import io.github.itaudio.agentplatform.spi.capability.WorkingMemoryPort;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.util.Set;

/**
 * 工作记忆能力（{@code memory.working}）—— 当前任务执行过程中的中间状态。
 *
 * <p><b>能力自身提供读写入口（R-T4-F1）</b>：本能力持有并暴露
 * {@link WorkingMemoryPort} —— 一个<b>框架无关</b>的端口，
 * 表达「任务列表 / 计划模式开关 / 任务增删 / 任务上下文读写」这组动作。
 * 先前版本把框架的任务上下文以 {@link Object} 返回，
 * 调用方要使用只能自行强转回框架类型 —— 那就直接冲突于适配边界，
 * 故该死端已删除。
 *
 * <p><b>作用范围</b>：单个任务（{@code taskId}）的执行中间态，
 * 例如「当前处于起草阶段」「已收集的资料清单」。
 * 任务之间互不可见；任务结束后经 {@link WorkingMemoryPort#clearTask(String)} 清理。
 *
 * <p><b>默认召回语义（R-T4-F7）</b>：端口维护一个显式的「当前任务上下文」。
 * 绑定后该任务成为默认召回集合的唯一成员；
 * <b>未绑定时默认召回集合为空</b> —— 上一任务的内容不会被默认召回。
 * 这不是「API 形状的副产品」，而是端口显式实现的机制。
 *
 * <p><b>存储构成 —— 键值中间态的单一数据源</b>：
 * <ul>
 *   <li><b>框架侧</b>：{@code TaskContextState} 与 {@code PlanModeContextState}
 *       （任务清单与计划模式状态），经 adapter 的端口实现以框架无关动作暴露；</li>
 *   <li><b>平台侧</b>：本能力持有的 {@link TaskMemoryStore}
 *       （默认 {@link InMemoryTaskMemoryStore}）—— 任务级键值中间态。</li>
 * </ul>
 * 两者<b>作用域一致、载体分离</b>：框架侧承载任务清单与计划模式，
 * 平台侧承载键值中间态。
 *
 * <p><b>端口与能力共用同一份键值存储</b>：装配时能力把 {@code store} 注入端口
 * （{@code platformBuilder.workingMemory(store)}），
 * 端口的 {@code read} / {@code write} / {@code clearTask} 全部委托给该存储 ——
 * 因此能力持有的 {@link #store()} 与端口读到的是同一份数据，
 * 不会出现「两边各存一份、互相矛盾」的状态分叉，
 * {@link WorkingMemoryPort#clearTask(String)} 的清理承诺也完整兑现。
 *
 * <p><b>与长期/情景记忆的隔离</b>：工作记忆的存储是本能力<b>独占</b>的
 * {@link TaskMemoryStore} 实例，长期记忆与情景记忆各有独立契约
 * （Task 5 实现），三者之间不共享任何状态 ——
 * 因此「清理工作记忆不影响长期/情景记忆」是<b>结构性保证</b>，
 * 该保证已由 {@code LongTermAndEpisodicMemoryCapabilityTest}
 * 的「清理工作记忆不影响长期记忆与情景记忆」用例实测验证。
 *
 * <p><b>提示词</b>：工作记忆以 {@link PromptPriority#WORKING_MEMORY} 优先级
 * 贡献一段摘要片段，供合成器按固定优先级渲染。
 */
public final class WorkingMemoryCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "memory.working";

    /** 配置键：任务数上限。 */
    public static final String CONFIG_MAX_TASKS = "maxTasks";

    /** 配置键：单任务条目数上限。 */
    public static final String CONFIG_MAX_ITEMS_PER_TASK = "maxItemsPerTask";

    /** 配置键：淘汰策略。 */
    public static final String CONFIG_EVICTION = "eviction";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code memory.working} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS =
            Set.of(CONFIG_MAX_TASKS, CONFIG_MAX_ITEMS_PER_TASK, CONFIG_EVICTION);

    /** 合法的淘汰策略集合。 */
    private static final Set<String> SUPPORTED_EVICTIONS = Set.of("LRU", "FIFO");

    /** 任务级工作记忆存储 —— 本能力独占，与长期/情景记忆完全分离。 */
    private final TaskMemoryStore store;

    /** 工作记忆端口；装配前为 {@code null}，装配后为可用的端口实现。 */
    private volatile WorkingMemoryPort port;

    /** 生效的任务数上限；装配期按配置刷新。 */
    private volatile Integer maxTasks;

    /** 生效的单任务条目数上限；装配期按配置刷新。 */
    private volatile Integer maxItemsPerTask;

    /** 生效的淘汰策略；装配期按配置刷新。 */
    private volatile LimitedWorkingMemoryPort.Eviction eviction =
            LimitedWorkingMemoryPort.Eviction.LRU;

    /**
     * 以默认的内存态存储创建。
     */
    public WorkingMemoryCapability() {
        this(new InMemoryTaskMemoryStore());
    }

    /**
     * 以给定的存储创建。
     *
     * @param store 任务级工作记忆存储；不可为 {@code null}
     */
    public WorkingMemoryCapability(TaskMemoryStore store) {
        if (store == null) {
            throw new IllegalArgumentException("任务级记忆存储不能为空");
        }
        this.store = store;
    }

    /**
     * 返回本能力的任务级工作记忆存储。
     *
     * <p><b>与端口是同一份数据</b>：装配时本能力把该存储注入端口
     * （{@code platformBuilder.workingMemory(store)}），
     * 端口的 {@code read} / {@code write} / {@code clearTask} 全部委托给它 ——
     * 因此经本方法写入的值，端口立即可读；经端口清理后，本方法也读不到。
     *
     * @return 任务级工作记忆存储
     */
    public TaskMemoryStore store() {
        return store;
    }

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void validate(CapabilityContext context) {
        Integer maxTasks =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_TASKS);
        if (maxTasks != null && maxTasks <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_TASKS + " 必须为正整数");
        }
        Integer maxItems =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_ITEMS_PER_TASK);
        if (maxItems != null && maxItems <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_ITEMS_PER_TASK + " 必须为正整数");
        }
        String eviction = CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_EVICTION, "LRU");
        if (!SUPPORTED_EVICTIONS.contains(eviction)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_EVICTION + " 只支持 "
                            + SUPPORTED_EVICTIONS + "，收到: " + eviction);
        }
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        context.contributePrompt(
                PromptPriority.WORKING_MEMORY,
                "工作记忆：任务级中间状态按任务隔离存放，任务结束后可按任务清理；"
                        + "本轮任务可用的中间态由调用方经任务级存储提供。");

        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);
        // 工作记忆端口 —— 框架无关的 SPI 契约，
        // 覆盖框架侧的任务清单与计划模式上下文，不再以 Object 句柄外泄。
        //
        // 端口的键值中间态落在<b>本能力持有的 store</b> 上 ——
        // 端口与能力因此操作同一份数据，不存在「两边各存一份」的矛盾状态。
        //
        // 限额与淘汰（maxTasks / maxItemsPerTask / eviction）是平台策略 ——
        // 在 core 层施加，不下推到 adapter：换任务清单载体时限额口径不变。
        Integer configuredMaxTasks =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_TASKS);
        Integer configuredMaxItems =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_ITEMS_PER_TASK);
        LimitedWorkingMemoryPort.Eviction configuredEviction =
                LimitedWorkingMemoryPort.Eviction.valueOf(
                        CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_EVICTION, "LRU"));
        this.maxTasks = configuredMaxTasks;
        this.maxItemsPerTask = configuredMaxItems;
        this.eviction = configuredEviction;
        this.port = new LimitedWorkingMemoryPort(
                platformBuilder.workingMemory(store),
                configuredMaxTasks,
                configuredMaxItems,
                configuredEviction);
    }

    /**
     * 返回生效的任务数上限。
     *
     * @return 任务数上限；未配置时为 {@code null}（不限）
     */
    public Integer maxTasks() {
        return maxTasks;
    }

    /**
     * 返回生效的单任务条目数上限。
     *
     * @return 单任务条目数上限；未配置时为 {@code null}（不限）
     */
    public Integer maxItemsPerTask() {
        return maxItemsPerTask;
    }

    /**
     * 返回生效的淘汰策略。
     *
     * @return 淘汰策略
     */
    public String eviction() {
        return eviction.name();
    }

    /**
     * 返回工作记忆端口。
     *
     * <p><b>可用性</b>：能力经 {@link #apply} 装配后端口即被填充；
     * 未经装配（能力未注册 / 未声明）时返回 {@code null} ——
     * 这正是「移除该能力后端口不可用」的可断言事实。
     *
     * @return 工作记忆端口；未装配时为 {@code null}
     */
    public WorkingMemoryPort port() {
        return port;
    }
}
