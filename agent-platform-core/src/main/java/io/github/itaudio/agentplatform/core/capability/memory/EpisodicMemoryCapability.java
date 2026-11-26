package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.memory.episodic.ConsolidationScheduler;
import io.github.itaudio.agentplatform.core.memory.episodic.ConsolidationService;
import io.github.itaudio.agentplatform.core.memory.episodic.DecayPolicy;
import io.github.itaudio.agentplatform.core.memory.episodic.EpisodicMemoryService;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * 情景记忆能力（{@code memory.episodic}）—— 跨会话的经历与事件。
 *
 * <p><b>能力自身提供读写入口</b>：本能力持有并暴露 {@link EpisodicStore}
 * 与叠加了平台策略的 {@link EpisodicMemoryService} ——
 * 调用方经<b>能力</b>读写情景记忆，不绕到别的门面去测。
 *
 * <p><b>衰减与归并是平台策略（R-T5-3）</b>：本能力在 core 层持有
 * {@link DecayPolicy} 与 {@link ConsolidationService}，
 * 作用于存储返回的记录。存储层只负责存取与原始权重 ——
 * 换存储不会让衰减语义漂移。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：本能力<b>不</b>参与作用域过滤，
 * 也不向调用方暴露「按指定主体召回」的口子。
 *
 * <p><b>提示词注入</b>：装配期把情景记忆摘要注入
 * {@link PromptPriority#WORKING_MEMORY} 之后的位置 ——
 * 情景记忆是「发生过的事」，与工作记忆同属近期经验，
 * 但时效性强于长期记忆，故排在长期记忆之前。
 *
 * <p><b>存储由配置选择（与后端选择同构）</b>：装配期读
 * {@code memory.episodic.store} 配置解析生效的存储 ——
 * <b>智能体定义的结构部分不含任何存储标识</b>，
 * 换存储时同一份定义无需修改。
 * 配置的存储未注册 → <b>装配期失败</b>并指明存储不可用，
 * SHALL NOT 静默回退到默认存储。
 *
 * <p><b>未声明即不可用</b>：本能力实现可能<b>已注册</b>但当前定义<b>未声明</b>它。
 * 此时读写入口（{@link #append(String)} / {@link #recall(String)} /
 * {@link #consolidate()} / {@link #archived(int)}）一律抛
 * {@link IllegalStateException}，
 * 不产生任何存储与读写行为 —— 这是<b>结构上</b>的事实，不是「恰好没人调」。
 * 门禁在 {@link #apply} 中置位，并由 {@link #onAssemblyStart()} 按装配周期重置。
 */
public final class EpisodicMemoryCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "memory.episodic";

    /** 配置键：召回条数上限。 */
    public static final String CONFIG_TOP_K = "topK";

    /** 配置键：半衰期（小时）。 */
    public static final String CONFIG_HALF_LIFE_HOURS = "halfLifeHours";

    /** 配置键：最小权重阈值。 */
    public static final String CONFIG_MIN_WEIGHT = "minWeight";

    /** 配置键：存储实现选择。 */
    public static final String CONFIG_STORE = "store";

    /** 配置键：是否启用定期归并。 */
    public static final String CONFIG_CONSOLIDATION_ENABLED = "consolidationEnabled";

    /** 配置键：定期归并的周期（分钟）。 */
    public static final String CONFIG_CONSOLIDATION_INTERVAL_MINUTES = "consolidationIntervalMinutes";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code memory.episodic} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_TOP_K,
            CONFIG_HALF_LIFE_HOURS,
            CONFIG_MIN_WEIGHT,
            CONFIG_STORE,
            CONFIG_CONSOLIDATION_ENABLED,
            CONFIG_CONSOLIDATION_INTERVAL_MINUTES);

    /** 存储取值：mem0。 */
    public static final String STORE_MEM0 = "MEM0";

    /** 存储取值：内存态。 */
    public static final String STORE_IN_MEMORY = "IN_MEMORY";

    /** 默认召回条数。 */
    public static final int DEFAULT_TOP_K = 5;

    /** 默认半衰期（小时）。 */
    public static final int DEFAULT_HALF_LIFE_HOURS = 72;

    /** 默认最小权重阈值。 */
    public static final double DEFAULT_MIN_WEIGHT = 0.1d;

    /** 定期归并默认关闭 —— 装配不产生后台线程。 */
    public static final boolean DEFAULT_CONSOLIDATION_ENABLED = false;

    /** 定期归并的默认周期（分钟）。 */
    public static final int DEFAULT_CONSOLIDATION_INTERVAL_MINUTES =
            (int) ConsolidationScheduler.DEFAULT_INTERVAL_MINUTES;

    /** 合法的存储取值集合。 */
    private static final java.util.Set<String> SUPPORTED_STORES =
            java.util.Set.of(STORE_MEM0, STORE_IN_MEMORY);

    /** 情景记忆存储 —— 装配期按 {@code store} 配置解析后生效。 */
    private volatile EpisodicStore store;

    /**
     * 情景记忆存储注册表 —— 装配期按 {@code store} 配置解析生效存储。
     *
     * <p><b>可为空</b>：只有当配置未指定存储时（缺省或 {@code IN_MEMORY}）
     * 才需要构造注入的存储。配置指定了存储时，<b>只从注册表取</b>。
     */
    private final EpisodicStoreRegistry storeRegistry;

    /**
     * 本次装配是否声明并装配了本能力。
     *
     * <p><b>为什么要有这个开关</b>：能力实现可能<b>已注册</b>但定义<b>未声明</b>它。
     * spec 要求「未启用的记忆层 SHALL NOT 产生任何存储与读写行为」，
     * 而「构造器注入存储」意味着能力对象一旦存在，存储就已在手边 ——
     * 若读写入口不加门禁，「未启用」就只是「恰好没人调」，
     * 而不是结构上不可违反的事实。
     *
     * <p>门禁在 {@link #apply} 中置位：{@code apply} 只对<b>已声明</b>的能力执行，
     * 因此「被声明」与「入口可用」严格等价。
     */
    private volatile boolean assembled;

    /** 衰减策略。 */
    private final DecayPolicy defaultDecayPolicy;

    /** 归并策略。 */
    private final ConsolidationService consolidationService;

    /** 时钟 —— 决定评估时刻。 */
    private final Clock clock;

    /**
     * 定期归并的调度器 —— {@code null} 表示未启用。
     *
     * <p><b>默认不启用</b>：装配不产生后台线程。
     * 只有配置显式开启 {@code consolidationEnabled} 时才创建并启动。
     *
     * <p><b>为什么字段可为 {@code null}</b>：调度器持有线程池，
     * 未启用时连对象都不该存在 —— 否则「未启用」就只是「恰好没调 start()」，
     * 而不是结构上的事实。
     */
    private volatile ConsolidationScheduler scheduler;

    /**
     * 装配期解析出的归并周期 —— 由 {@code consolidationIntervalMinutes} 决定。
     *
     * <p><b>为什么不是 final</b>：周期是<b>配置</b>，装配期才知道取值。
     */
    private volatile Duration consolidationInterval =
            Duration.ofMinutes(DEFAULT_CONSOLIDATION_INTERVAL_MINUTES);

    /** 召回条数上限；装配期按配置刷新。 */
    private volatile int topK = DEFAULT_TOP_K;

    /**
     * 装配期解析出的衰减策略 —— 由 {@code halfLifeHours} / {@code minWeight} 配置决定。
     *
     * <p><b>为什么不是 final</b>：衰减参数是<b>配置</b>，装配期才知道取值。
     * 若策略在构造时固定，配置写了也不生效 ——
     * 那正是「配置键被校验但从不生效」的典型形态。
     */
    private volatile DecayPolicy decayPolicy;

    /**
     * 以默认策略创建。
     *
     * @param store 情景记忆存储；不可为 {@code null}
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public EpisodicMemoryCapability(EpisodicStore store) {
        this(store, new DecayPolicy(Duration.ofHours(DEFAULT_HALF_LIFE_HOURS), DEFAULT_MIN_WEIGHT),
                new ConsolidationService(), Clock.systemUTC());
    }

    /**
     * 以给定策略创建。
     *
     * @param store                情景记忆存储；不可为 {@code null}
     * @param decayPolicy          默认衰减策略；不可为 {@code null}
     * @param consolidationService 归并策略；不可为 {@code null}
     * @param clock                时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public EpisodicMemoryCapability(
            EpisodicStore store,
            DecayPolicy decayPolicy,
            ConsolidationService consolidationService,
            Clock clock) {
        this(null, store, decayPolicy, consolidationService, clock);
    }

    /**
     * 以给定注册表与默认存储创建 —— <b>存储可由配置选择</b>。
     *
     * <p>装配期读 {@code memory.episodic.store} 配置：
     * <ul>
     *   <li>取值命中注册表 → 用该存储；</li>
     *   <li>取值未注册 → <b>装配期失败</b>并指明存储不可用，
     *       SHALL NOT 静默回退到默认存储；</li>
     *   <li>未配置或取值为 {@code IN_MEMORY} → 用构造注入的存储。</li>
     * </ul>
     *
     * @param registry             存储注册表；可为空（此时只支持 {@code IN_MEMORY}）
     * @param defaultStore         默认存储；不可为 {@code null}
     * @param decayPolicy          默认衰减策略；不可为 {@code null}
     * @param consolidationService 归并策略；不可为 {@code null}
     * @param clock                时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public EpisodicMemoryCapability(
            EpisodicStoreRegistry registry,
            EpisodicStore defaultStore,
            DecayPolicy decayPolicy,
            ConsolidationService consolidationService,
            Clock clock) {
        if (defaultStore == null) {
            throw new IllegalArgumentException("默认情景记忆存储不能为空");
        }
        if (decayPolicy == null) {
            throw new IllegalArgumentException("衰减策略不能为空");
        }
        if (consolidationService == null) {
            throw new IllegalArgumentException("归并策略不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.storeRegistry = registry;
        this.store = defaultStore;
        this.defaultDecayPolicy = decayPolicy;
        this.decayPolicy = decayPolicy;
        this.consolidationService = consolidationService;
        this.clock = clock;
    }

    /**
     * 返回本能力持有的情景记忆存储。
     *
     * @return 情景记忆存储
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public EpisodicStore store() {
        requireAssembled();
        return store;
    }

    /**
     * 返回本能力持有的情景记忆服务（叠加了衰减与归档的平台策略）。
     *
     * @return 情景记忆服务
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public EpisodicMemoryService service() {
        requireAssembled();
        return new EpisodicMemoryService(store, decayPolicy, consolidationService, clock);
    }

    /**
     * 追加一条情景记忆。
     *
     * @param content 情景内容；不可为 {@code null}
     * @return 写入后的情景
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public Episode append(String content) {
        requireAssembled();
        return store.append(content);
    }

    /**
     * 召回情景记忆 —— 陈旧记忆已退出召回集。
     *
     * @param query 检索词；不可为空白
     * @return 仍活跃的情景
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<Episode> recall(String query) {
        requireAssembled();
        return service().recall(query, topK);
    }

    /**
     * 执行归并 —— 合并相近重复的情景，且信息不丢。
     *
     * @return 归并产生的情景列表
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<Episode> consolidate() {
        requireAssembled();
        return service().consolidate();
    }

    /**
     * 查询已归档的情景 —— 供审计与追溯使用。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 当前作用域下已归档的情景列表
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<Episode> archived(int topK) {
        requireAssembled();
        return store.archived(topK);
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
        Integer configuredTopK =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TOP_K);
        if (configuredTopK != null && configuredTopK <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_TOP_K + " 必须为正整数");
        }
        Integer halfLifeHours =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_HALF_LIFE_HOURS);
        if (halfLifeHours != null && halfLifeHours <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_HALF_LIFE_HOURS + " 必须为正整数");
        }
        Double minWeight =
                CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_MIN_WEIGHT);
        if (minWeight != null && (minWeight < 0.0d || minWeight > 1.0d)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MIN_WEIGHT + " 必须为 0 到 1 之间的数值");
        }
        String configuredStore =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_STORE, STORE_IN_MEMORY);
        if (!SUPPORTED_STORES.contains(configuredStore)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_STORE + " 只支持 "
                            + SUPPORTED_STORES + "，收到: " + configuredStore);
        }
        Integer consolidationIntervalMinutes = CapabilityConfigs.optionalIntValue(
                context, CAPABILITY_ID, CONFIG_CONSOLIDATION_INTERVAL_MINUTES);
        if (consolidationIntervalMinutes != null && consolidationIntervalMinutes <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_CONSOLIDATION_INTERVAL_MINUTES
                            + " 必须为正整数");
        }
        // 配置的存储必须已注册 —— 未注册即装配期失败并指明存储不可用，
        // SHALL NOT 静默回退到默认存储。
        resolveConfiguredStore(configuredStore);
    }

    /**
     * 按配置解析生效的情景记忆存储。
     *
     * <p><b>不静默回退</b>：配置指定了 {@code MEM0} 而部署侧未注册它时，
     * 直接抛异常 —— 否则用户改了配置却仍写进内存态存储，系统还不吭声。
     *
     * <p><b>{@code IN_MEMORY} 的语义</b>：它是<b>平台侧内建</b>的取值 ——
     * 表示「用构造注入的那个存储」，不需要注册。
     *
     * @param configuredStore 配置的 {@code store} 取值；不可为 {@code null}
     * @return 生效的情景记忆存储
     * @throws IllegalStateException 配置指定的存储未注册时抛出
     */
    private EpisodicStore resolveConfiguredStore(String configuredStore) {
        if (STORE_IN_MEMORY.equals(configuredStore)) {
            return store;
        }
        if (storeRegistry == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的情景记忆存储在当前环境不可用: "
                            + configuredStore + "（未注册任何存储，装配失败，不做静默回退）");
        }
        // registry.resolve 在未注册时抛出并指明不可用 —— 不回退。
        return storeRegistry.resolve(configuredStore);
    }

    @Override
    public void onAssemblyStart() {
        // 每次装配开始前回到「未装配」状态 ——
        // 能力实例长期存活，若不重置，上一次被声明过就会让本次未声明的
        // 记忆层保留可用的读写入口。
        this.assembled = false;
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        Integer configuredTopK =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_TOP_K);
        this.topK = configuredTopK == null ? DEFAULT_TOP_K : configuredTopK;
        // 存储由 store 配置决定 —— 换存储时同一份定义无需修改。
        // 不接这一步，配置写了也不生效：写入的仍是构造注入的那个存储。
        String configuredStore =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_STORE, STORE_IN_MEMORY);
        this.store = resolveConfiguredStore(configuredStore);
        // 衰减参数来自配置 —— 装配期把 halfLifeHours / minWeight 落到 DecayPolicy 上。
        // 不接这一步，配置写了也不生效：衰减口径仍是构造时的默认值。
        this.decayPolicy = buildDecayPolicy(context);
        // 定期归并的周期来自配置 —— 装配期把 consolidationIntervalMinutes 落到调度器上。
        this.consolidationInterval = buildConsolidationInterval(context);
        // 本能力已被定义声明并装配 —— 读写入口自此可用。
        this.assembled = true;
        // 定期归并：只有配置显式开启才启动调度（默认关闭 —— 装配不产生后台线程）。
        startConsolidationScheduler(context);

        context.contributePrompt(
                PromptPriority.WORKING_MEMORY,
                "情景记忆：跨会话的经历与事件，按半衰期施加时间衰减；"
                        + "权重低于阈值的陈旧记忆退出活跃召回集但保留归档，内容可追溯。");
    }

    /**
     * 从定义配置解析定期归并的周期。
     *
     * <p><b>配置值优先，缺省才回落到默认值</b>：
     * {@code consolidationIntervalMinutes} 决定「多久归并一次」。
     *
     * @param context 能力执行上下文
     * @return 装配期生效的归并周期
     */
    private Duration buildConsolidationInterval(CapabilityContext context) {
        Integer intervalMinutes = CapabilityConfigs.optionalIntValue(
                context, CAPABILITY_ID, CONFIG_CONSOLIDATION_INTERVAL_MINUTES);
        if (intervalMinutes == null) {
            return Duration.ofMinutes(DEFAULT_CONSOLIDATION_INTERVAL_MINUTES);
        }
        return Duration.ofMinutes(intervalMinutes);
    }

    /**
     * 按配置启动定期归并的调度器。
     *
     * <p><b>默认不启动</b>：配置未显式开启 {@code consolidationEnabled} 时，
     * 本能力不创建调度器对象、更不产生后台线程 ——
     * 装配不该在用户没要求的情况下引入一个周期性的隐式行为。
     *
     * <p><b>重复装配不叠加</b>：已存在调度器时先关闭旧的再按新配置重建，
     * 避免「装配两次 = 两个调度线程」。
     *
     * @param context 能力执行上下文
     */
    private void startConsolidationScheduler(CapabilityContext context) {
        boolean enabled = CapabilityConfigs.booleanValue(
                context, CAPABILITY_ID, CONFIG_CONSOLIDATION_ENABLED, DEFAULT_CONSOLIDATION_ENABLED);
        stopConsolidationScheduler();
        if (!enabled) {
            return;
        }
        ConsolidationScheduler created = new ConsolidationScheduler(
                this::consolidateQuietly,
                // 动作标识必须原样透传 —— 归并失败要记 AUDIT_FAILURE_ACTION，
                // 若在此处硬编码成功动作，失败就只剩一段混在成功明细里的文本，
                // 运维无从区分成功与失败。
                (action, detail) -> context.audit().record(action, detail),
                consolidationInterval);
        this.scheduler = created;
        created.start();
    }

    /**
     * 执行归并且不外泄异常 —— 供调度线程调用。
     *
     * <p><b>为什么吞掉异常</b>：调度线程的任务一旦抛出未捕获异常，
     * 后续周期全部不再执行。归并失败（存储层偶发故障）不应让归并永久停摆。
     * 失败由 {@link ConsolidationScheduler} 记入审计。
     */
    private void consolidateQuietly() {
        service().consolidate();
    }

    /**
     * 停止定期归并的调度器 —— 若已启动则关闭线程池。
     *
     * <p>幂等：未启动时无副作用。
     */
    public void stopConsolidationScheduler() {
        ConsolidationScheduler current = this.scheduler;
        if (current == null) {
            return;
        }
        this.scheduler = null;
        current.close();
    }

    /**
     * 关闭本能力持有的调度器。
     *
     * <p><b>生命周期随装配/容器关闭而终止</b>：调度器持有后台线程，
     * 不关闭就会在线程池里一直跑 —— 容器关闭时线程未回收，
     * 下一轮部署又起一批。宿主（runtime / starter）在 bean 销毁时调用本方法。
     */
    public void close() {
        stopConsolidationScheduler();
    }

    /**
     * 返回本能力是否已启用定期归并调度。
     *
     * @return 已启用返回 {@code true}
     */
    public boolean consolidationScheduled() {
        ConsolidationScheduler current = this.scheduler;
        return current != null && current.started();
    }

    /**
     * 返回定期归并的周期。
     *
     * @return 归并周期
     */
    public Duration consolidationInterval() {
        return consolidationInterval;
    }

    /**
     * 从定义配置构造衰减策略。
     *
     * <p><b>配置值优先，缺省才回落到默认值</b>：
     * {@code halfLifeHours} 决定「经过多久权重减半」，
     * {@code minWeight} 决定「低于多少权重即退出活跃召回集」。
     * 两者都未配置时才用构造时给定的默认策略。
     *
     * @param context 能力执行上下文
     * @return 装配期生效的衰减策略
     */
    private DecayPolicy buildDecayPolicy(CapabilityContext context) {
        Integer halfLifeHours =
                CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_HALF_LIFE_HOURS);
        Double minWeight =
                CapabilityConfigs.optionalDoubleValue(context, CAPABILITY_ID, CONFIG_MIN_WEIGHT);
        if (halfLifeHours == null && minWeight == null) {
            return defaultDecayPolicy;
        }
        Duration halfLife = halfLifeHours == null
                ? defaultDecayPolicy.halfLife()
                : Duration.ofHours(halfLifeHours);
        double threshold = minWeight == null ? defaultDecayPolicy.minWeight() : minWeight;
        return new DecayPolicy(halfLife, threshold);
    }

    /**
     * 断言本能力已被装配（定义声明了它）。
     *
     * <p>「未声明的记忆层不得产生任何存储与读写行为」必须<b>结构上</b>成立，
     * 不能靠「恰好没人调」。因此未装配时读写入口直接失败。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，"
                            + "不得产生任何存储与读写行为");
        }
    }

    /**
     * 返回本能力是否已被装配。
     *
     * @return 已装配返回 {@code true}
     */
    public boolean assembled() {
        return assembled;
    }

    /**
     * 返回当前生效的召回条数上限。
     *
     * @return 召回条数上限
     */
    public int topK() {
        return topK;
    }

    /**
     * 返回本能力持有的衰减策略。
     *
     * @return 衰减策略
     */
    public DecayPolicy decayPolicy() {
        return decayPolicy;
    }
}
