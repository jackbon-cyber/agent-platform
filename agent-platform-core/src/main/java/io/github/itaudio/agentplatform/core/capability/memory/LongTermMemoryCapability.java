package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.memory.episodic.DecayPolicy;
import io.github.itaudio.agentplatform.core.memory.longterm.LongTermMemoryService;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.memory.LongTermStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 长期记忆能力（{@code memory.longterm}）—— 跨会话沉淀的稳定知识。
 *
 * <p><b>能力自身提供读写入口（R-T4-F1 的教训）</b>：本能力持有并暴露
 * {@link LongTermStore} —— 调用方经<b>能力</b>读写长期记忆，
 * 不绕到别的门面去测。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：本能力<b>不</b>参与作用域过滤，
 * 也不向调用方暴露「按指定主体检索」的口子 ——
 * 存储实现经注入的 {@code ScopeResolver} 自行取得当前作用域并强制过滤。
 * 因此「检索不会返回别的主体的记忆」是<b>结构性保证</b>，
 * 而非依赖调用方自觉传入过滤参数。
 *
 * <p><b>提示词注入</b>：装配期把长期记忆内容注入
 * {@link PromptPriority#LONG_TERM_MEMORY} 位置（序号 500），
 * 介于工作记忆（400）与知识库检索（600）之间 ——
 * 长期记忆是「沉淀的稳定知识」，应当比当前任务的工作态更靠后，
 * 又应当比外部知识库更靠前。
 *
 * <p><b>与工作记忆 / 情景记忆的隔离</b>：三者各自持有<b>独立的存储实例</b>，
 * 不共享任何状态 ——
 * 因此「清理工作记忆不影响长期记忆」是结构性保证，而非约定。
 *
 * <p><b>存储由配置选择（与后端选择同构）</b>：装配期读
 * {@code memory.longterm.store} 配置解析生效的存储 ——
 * <b>智能体定义的结构部分不含任何存储标识</b>，
 * 换存储时同一份定义无需修改。
 * 配置的存储未注册 → <b>装配期失败</b>并指明存储不可用，
 * SHALL NOT 静默回退到默认存储。
 *
 * <p><b>未声明即不可用</b>：本能力实现可能<b>已注册</b>但当前定义<b>未声明</b>它。
 * 此时读写入口（{@link #remember(String)} / {@link #search(String)} /
 * {@link #forget(String)} / {@link #consolidate(List)} / {@link #archived(int)}）
 * 一律抛 {@link IllegalStateException}，
 * 不产生任何存储与读写行为 —— 这是<b>结构上</b>的事实，不是「恰好没人调」。
 * 门禁在 {@link #apply} 中置位，并由 {@link #onAssemblyStart()} 按装配周期重置。
 */
public final class LongTermMemoryCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "memory.longterm";

    /** 配置键：召回条数上限。 */
    public static final String CONFIG_TOP_K = "topK";

    /** 配置键：半衰期（小时）。 */
    public static final String CONFIG_HALF_LIFE_HOURS = "halfLifeHours";

    /** 配置键：最小权重阈值。 */
    public static final String CONFIG_MIN_WEIGHT = "minWeight";

    /** 配置键：存储实现选择。 */
    public static final String CONFIG_STORE = "store";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code memory.longterm} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_TOP_K, CONFIG_HALF_LIFE_HOURS, CONFIG_MIN_WEIGHT, CONFIG_STORE);

    /** 存储取值：PostgreSQL + pgvector。 */
    public static final String STORE_PG_VECTOR = "PG_VECTOR";

    /** 存储取值：内存态。 */
    public static final String STORE_IN_MEMORY = "IN_MEMORY";

    /** 默认召回条数。 */
    public static final int DEFAULT_TOP_K = 5;

    /** 默认半衰期（小时）。 */
    public static final int DEFAULT_HALF_LIFE_HOURS = 8760;

    /** 默认最小权重阈值。 */
    public static final double DEFAULT_MIN_WEIGHT = 0.1d;

    /** 合法的存储取值集合。 */
    private static final java.util.Set<String> SUPPORTED_STORES =
            java.util.Set.of(STORE_PG_VECTOR, STORE_IN_MEMORY);

    /** 长期记忆存储 —— 装配期按 {@code store} 配置解析后生效。 */
    private volatile LongTermStore store;

    /**
     * 长期记忆存储注册表 —— 装配期按 {@code store} 配置解析生效存储。
     *
     * <p><b>可为空</b>：只有当配置未指定存储时（缺省或 {@code IN_MEMORY}）
     * 才需要构造注入的存储。配置指定了存储时，<b>只从注册表取</b>。
     *
     * <p><b>它同时承载「部署级默认存储」</b>：
     * 端口绑定阶段写入的部署级默认存储登记在本注册表上 ——
     * 注册表是能力与部署侧之间唯一的信息通道，
     * 让能力额外持有一份字段只会多出一个可能不同步的状态。
     */
    private final LongTermStoreRegistry storeRegistry;

    /** 时钟 —— 决定衰减评估时刻。 */
    private final Clock clock;

    /**
     * 装配期解析出的衰减策略 —— 由 {@code halfLifeHours} / {@code minWeight} 配置决定。
     *
     * <p><b>为什么不是 final</b>：衰减参数是<b>配置</b>，装配期才知道取值。
     * 若策略在构造时固定，配置写了也不生效。
     */
    private volatile DecayPolicy decayPolicy;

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

    /** 召回条数上限；装配期按配置刷新。 */
    private volatile int topK = DEFAULT_TOP_K;

    /**
     * 以给定存储创建。
     *
     * @param store 长期记忆存储；不可为 {@code null}
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public LongTermMemoryCapability(LongTermStore store) {
        this(store, Clock.systemUTC());
    }

    /**
     * 以给定存储与时钟创建。
     *
     * @param store 长期记忆存储；不可为 {@code null}
     * @param clock 时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public LongTermMemoryCapability(LongTermStore store, Clock clock) {
        this(null, store, clock);
    }

    /**
     * 以给定注册表与默认存储创建 —— <b>存储可由配置选择</b>。
     *
     * <p>装配期读 {@code memory.longterm.store} 配置：
     * <ul>
     *   <li>取值命中注册表 → 用该存储；</li>
     *   <li>取值未注册 → <b>装配期失败</b>并指明存储不可用，
     *       SHALL NOT 静默回退到默认存储；</li>
     *   <li>未配置或取值为 {@code IN_MEMORY} → 用构造注入的存储。</li>
     * </ul>
     *
     * @param registry       存储注册表；可为空（此时只支持 {@code IN_MEMORY}）
     * @param defaultStore   默认存储；不可为 {@code null}
     * @param clock          时钟；不可为 {@code null}
     * @throws IllegalArgumentException 默认存储或时钟为 {@code null} 时抛出
     */
    public LongTermMemoryCapability(
            LongTermStoreRegistry registry, LongTermStore defaultStore, Clock clock) {
        if (defaultStore == null) {
            throw new IllegalArgumentException("默认长期记忆存储不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.storeRegistry = registry;
        this.store = defaultStore;
        this.clock = clock;
        this.decayPolicy = new DecayPolicy(
                Duration.ofHours(DEFAULT_HALF_LIFE_HOURS), DEFAULT_MIN_WEIGHT);
    }

    /**
     * 以给定注册表与默认存储创建 —— 时钟取系统 UTC 时钟。
     *
     * @param registry     存储注册表；可为空
     * @param defaultStore 默认存储；不可为 {@code null}
     * @throws IllegalArgumentException 默认存储为 {@code null} 时抛出
     */
    public LongTermMemoryCapability(LongTermStoreRegistry registry, LongTermStore defaultStore) {
        this(registry, defaultStore, Clock.systemUTC());
    }

    /**
     * 返回本能力持有的长期记忆存储。
     *
     * <p><b>与能力是同一份数据</b>：能力写入的记忆立即可经本方法读出，
     * 不存在「能力与门面各存一份」的状态分叉。
     *
     * @return 长期记忆存储
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public LongTermStore store() {
        requireAssembled();
        return store;
    }

    /**
     * 记住一条长期记忆。
     *
     * @param content 记忆内容；不可为 {@code null}
     * @return 写入后的记录
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public MemoryRecord remember(String content) {
        requireAssembled();
        return store.remember(content);
    }

    /**
     * 检索长期记忆。
     *
     * @param query 检索词；不可为空白
     * @return 命中的记忆记录
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<MemoryRecord> search(String query) {
        requireAssembled();
        // 经衰减服务检索 —— 衰减口径由装配期的配置决定。
        return new LongTermMemoryService(store, decayPolicy, clock).search(query, topK);
    }

    /**
     * 遗忘一条长期记忆。
     *
     * @param id 记录标识；不可为空白
     * @return 是否确实移除了一条记录
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public boolean forget(String id) {
        requireAssembled();
        return store.forget(id);
    }

    /**
     * 归并若干条长期记忆。
     *
     * @param ids 待归并的记录标识；不可为空
     * @return 归并后的记录；无可归并的记录时返回空
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public java.util.Optional<MemoryRecord> consolidate(List<String> ids) {
        requireAssembled();
        return store.consolidate(ids);
    }

    /**
     * 查询已归档的长期记忆 —— 供审计与追溯使用。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 当前作用域下已归档的记录列表
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<MemoryRecord> archived(int topK) {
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
        // 配置的存储必须已注册 —— 未注册即装配期失败并指明存储不可用，
        // SHALL NOT 静默回退到默认存储。
        resolveConfiguredStore(configuredStore);
    }

    /**
     * 按配置解析生效的长期记忆存储。
     *
     * <p><b>不静默回退</b>：配置指定了 {@code PG_VECTOR} 而部署侧未注册它时，
     * 直接抛异常 —— 否则用户改了配置却仍写进内存态存储，系统还不吭声。
     *
     * <p><b>{@code IN_MEMORY} 的语义</b>：它是<b>平台侧内建</b>的取值 ——
     * 表示「用构造注入的那个存储」，不需要注册。
     *
     * @param configuredStore 配置的 {@code store} 取值；不可为 {@code null}
     * @return 生效的长期记忆存储
     * @throws IllegalStateException 配置指定的存储未注册时抛出
     */
    private LongTermStore resolveConfiguredStore(String configuredStore) {
        if (STORE_IN_MEMORY.equals(configuredStore)) {
            // 部署侧经端口选定了实现时，那个实现才是实际生效的存储 ——
            // 否则「部署配置选了 pgvector」与「能力实际写进内存态存储」
            // 会同时成立，配置写了却不生效。
            if (storeRegistry != null) {
                Optional<LongTermStore> deploymentDefault = storeRegistry.deploymentDefault();
                if (deploymentDefault.isPresent()) {
                    return deploymentDefault.get();
                }
            }
            return store;
        }
        if (storeRegistry == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的长期记忆存储在当前环境不可用: "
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
        // 不接这一步，配置写了也不生效：衰减口径仍是默认值。
        this.decayPolicy = buildDecayPolicy(context);
        // 本能力已被定义声明并装配 —— 读写入口自此可用。
        this.assembled = true;

        // 装配期把长期记忆内容注入提示词 —— 固定优先级 LONG_TERM_MEMORY（500），
        // 合成顺序只取决于片段内容与该固定序号，与装配顺序无关。
        context.contributePrompt(
                PromptPriority.LONG_TERM_MEMORY,
                "长期记忆：跨会话沉淀的稳定知识，按当前归属主体自动隔离召回；"
                        + "记忆内容由本能力注入，调用方无需自行传入作用域过滤参数。");
    }

    /**
     * 从定义配置构造衰减策略。
     *
     * <p><b>配置值优先，缺省才回落到默认值</b>：
     * {@code halfLifeHours} 决定「经过多久权重减半」，
     * {@code minWeight} 决定「低于多少权重即退出活跃召回集」。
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
            return new DecayPolicy(Duration.ofHours(DEFAULT_HALF_LIFE_HOURS), DEFAULT_MIN_WEIGHT);
        }
        Duration halfLife = halfLifeHours == null
                ? Duration.ofHours(DEFAULT_HALF_LIFE_HOURS)
                : Duration.ofHours(halfLifeHours);
        double threshold = minWeight == null ? DEFAULT_MIN_WEIGHT : minWeight;
        return new DecayPolicy(halfLife, threshold);
    }

    /**
     * 返回装配期生效的衰减策略。
     *
     * @return 衰减策略
     */
    public DecayPolicy decayPolicy() {
        return decayPolicy;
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
}
