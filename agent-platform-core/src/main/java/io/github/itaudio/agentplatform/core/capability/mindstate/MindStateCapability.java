package io.github.itaudio.agentplatform.core.capability.mindstate;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 心智状态能力（{@code memory.mindstate}）—— 对某个主体当下状态的<b>推断判断</b>。
 *
 * <p><b>它与情景记忆、与知识库是三种不同的东西</b>：
 * <ul>
 *   <li><b>情景记忆</b>承载<b>发生过的事</b> —— 客观、不可变；</li>
 *   <li><b>心智状态</b>承载<b>推断出的判断</b> —— 可错、可纠正、可归档；</li>
 *   <li><b>知识库</b>承载<b>世界事实</b> —— 只读、与人无关。</li>
 * </ul>
 * 把三者混在一处，就再也分不清「这是记录下来的」与「这是猜出来的」——
 * 而用户纠正一条猜测时，被改的应该是<b>猜测</b>，不是<b>记录</b>。
 *
 * <p><b>能力自身提供读写入口</b>：本能力持有并暴露
 * {@link MindStatePort} —— 调用方经<b>能力</b>读写心智状态，
 * 不绕到别的门面去测。
 *
 * <p><b>作用域过滤由存储层保证</b>：本能力<b>不</b>参与作用域过滤，
 * 也不向调用方暴露「按指定主体检索」的口子 ——
 * 存储实现经注入的 {@code ScopeResolver} 自行取得当前作用域并强制过滤。
 * 因此「检索不会返回别的主体的状态」是<b>结构性保证</b>，
 * 而非依赖调用方自觉传入过滤参数。
 *
 * <p><b>存储由配置选择</b>：装配期读 {@code memory.mindstate.store} 配置
 * 解析生效的存储 ——
 * <b>智能体定义的结构部分不含任何存储标识</b>，
 * 换存储时同一份定义无需修改。
 * 配置的存储未注册 → <b>装配期失败</b>并指明存储不可用，
 * SHALL NOT 静默回退到默认存储。
 *
 * <p><b>未声明即不可用</b>：本能力实现可能<b>已注册</b>但当前定义<b>未声明</b>它。
 * 此时读写入口一律抛 {@link IllegalStateException}，
 * 不产生任何存储与读写行为 —— 这是<b>结构上</b>的事实，不是「恰好没人调」。
 * 门禁在 {@link #apply} 中置位，并由 {@link #onAssemblyStart()} 按装配周期重置。
 */
public final class MindStateCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "memory.mindstate";

    /** 配置键：存储实现选择。 */
    public static final String CONFIG_STORE = "store";

    /** 配置键：维度可见性开关 —— 哪些维度允许进入检索上下文。 */
    public static final String CONFIG_VISIBLE_DIMENSIONS = "visibleDimensions";

    /** 配置键：召回条数上限 —— 单次按维度取状态的上限。 */
    public static final String CONFIG_TOP_K = "topK";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code memory.mindstate} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_STORE, CONFIG_VISIBLE_DIMENSIONS, CONFIG_TOP_K);

    /** 默认召回条数。 */
    public static final int DEFAULT_TOP_K = 20;

    /** 心智状态存储 —— 装配期按 {@code store} 配置解析后生效。 */
    private volatile MindStatePort store;

    /** 心智状态存储注册表 —— 装配期按 {@code store} 配置解析生效存储。 */
    private final MindStateRegistry storeRegistry;

    /**
     * 本次装配是否声明并装配了本能力。
     *
     * <p><b>为什么要有这个开关</b>：
     * 「构造器注入存储」意味着能力对象一旦存在，存储就已在手边 ——
     * 若读写入口不加门禁，「未启用」就只是「恰好没人调」，
     * 而不是结构上不可违反的事实。
     */
    private volatile boolean assembled;

    /** 维度可见性 —— 空集合表示「全部维度可见」。 */
    private volatile Set<String> visibleDimensions = Set.of();

    /** 召回条数上限；装配期按配置刷新。 */
    private volatile int topK = DEFAULT_TOP_K;

    /**
     * 以给定注册表与默认存储创建 —— <b>存储可由配置选择</b>。
     *
     * <p>装配期读 {@code memory.mindstate.store} 配置：
     * <ul>
     *   <li>取值命中注册表 → 用该存储；</li>
     *   <li>取值未注册 → <b>装配期失败</b>并指明存储不可用，
     *       SHALL NOT 静默回退到默认存储；</li>
     *   <li>未配置 → 用部署级默认存储（若有），否则用构造注入的存储。</li>
     * </ul>
     *
     * @param registry     存储注册表；可为空（此时只支持构造注入的存储）
     * @param defaultStore 默认存储；不可为 {@code null}
     * @throws IllegalArgumentException 默认存储为 {@code null} 时抛出
     */
    public MindStateCapability(MindStateRegistry registry, MindStatePort defaultStore) {
        if (defaultStore == null) {
            throw new IllegalArgumentException("默认心智状态存储不能为空");
        }
        this.storeRegistry = registry;
        this.store = defaultStore;
    }

    /**
     * 以给定存储创建 —— 无注册表，存储不可由配置选择。
     *
     * @param store 心智状态存储；不可为 {@code null}
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public MindStateCapability(MindStatePort store) {
        this(null, store);
    }

    /**
     * 返回本能力持有的心智状态存储。
     *
     * <p><b>与能力是同一份数据</b>：能力写入的状态立即可经本方法读出，
     * 不存在「能力与门面各存一份」的状态分叉。
     *
     * @return 心智状态存储
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public MindStatePort store() {
        requireAssembled();
        return store;
    }

    /**
     * 记住一条心智状态。
     *
     * @param record 心智状态记录；不可为 {@code null}
     * @return 写入后的记录
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public MindStateRecord remember(MindStateRecord record) {
        requireAssembled();
        return store.upsert(record);
    }

    /**
     * 取某个维度下的心智状态。
     *
     * <p><b>维度可见性在此生效</b>：不在可见维度集合里的维度<b>一律不返回</b> ——
     * 「角色可见性」是装配期配置决定的边界，
     * 而配置若只在调用方自觉过滤，就成了<b>可绕过的</b>约束。
     *
     * @param dimension 状态维度标签；不可为空白
     * @return 该维度下的状态列表；维度不可见时返回空列表
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<MindStateRecord> statesOf(String dimension) {
        requireAssembled();
        if (!dimensionVisible(dimension)) {
            return List.of();
        }
        return store.byDimension(dimension);
    }

    /**
     * 按标识查找一条心智状态。
     *
     * @param id 状态标识；不可为空白
     * @return 心智状态记录；不存在时返回空
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public Optional<MindStateRecord> find(String id) {
        requireAssembled();
        return store.find(id);
    }

    /**
     * 纠正一条心智状态。
     *
     * @param id          状态标识；不可为空白
     * @param correctedBy 纠正来源；不可为空白
     * @return 是否确实纠正了一条状态
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public boolean correct(String id, String correctedBy) {
        requireAssembled();
        return store.correct(id, correctedBy);
    }

    /**
     * 删除当前作用域下的全部心智状态（含归档版本）。
     *
     * @return 是否确实删除了状态
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public boolean deleteAll() {
        requireAssembled();
        return store.deleteAll();
    }

    /**
     * 返回当前作用域下已归档的心智状态 —— 供审计与追溯使用。
     *
     * @param topK 返回条数上限；必须为正整数
     * @return 已归档的状态列表
     * @throws IllegalStateException 本能力未被装配（定义未声明它）时抛出
     */
    public List<MindStateRecord> archived(int topK) {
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
        String configuredStore =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_STORE, "");
        if (configuredStore.isBlank()) {
            // 未指定存储 —— 装配期用部署级默认存储（若有）或构造注入的存储。
            return;
        }
        // 配置的存储必须已注册 —— 未注册即装配期失败并指明存储不可用，
        // SHALL NOT 静默回退到默认存储。
        resolveConfiguredStore(configuredStore);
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

        String configuredStore =
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_STORE, "");
        this.store = resolveConfiguredStore(configuredStore);

        this.visibleDimensions = resolveVisibleDimensions(context);

        // 本能力已被定义声明并装配 —— 读写入口自此可用。
        this.assembled = true;

        // 装配期把心智状态的作用注入提示词 ——
        // 心智状态是「对用户的推断」，它应当出现在用户画像的位置，
        // 而不是与客观记忆混在一起。
        context.contributePrompt(
                PromptPriority.LONG_TERM_MEMORY,
                "心智状态：对用户当下状态的推断判断，按维度组织并带置信度；"
                        + "推断可能出错，用户纠正后以纠正结果为准。");
    }

    /**
     * 按配置解析生效的心智状态存储。
     *
     * <p><b>不静默回退</b>：配置指定了某个实现标识而部署侧未注册它时，
     * 直接抛异常 —— 否则用户改了配置却仍写进内存态存储，系统还不吭声。
     *
     * <p><b>公开的原因</b>：装配期的「配置指定了未注册的存储 → 失败」
     * 这条纪律需要被守护测试直接断言，
     * 而它<b>在装配路径上</b>不可被单独观察 ——
     * 只有把这个决策点暴露出来，测试才能验证「不回退」这件事。
     *
     * @param configuredStore 配置的 {@code store} 取值；可为空串（表示未指定）
     * @return 生效的心智状态存储
     * @throws IllegalStateException 配置指定的存储未注册时抛出
     */
    public MindStatePort resolveConfiguredStore(String configuredStore) {
        if (configuredStore == null || configuredStore.isBlank()) {
            // 未指定存储 —— 部署侧选定了实现时，那个实现才是实际生效的存储 ——
            // 否则「部署配置选了 pgvector」与「能力实际写进内存态存储」
            // 会同时成立，配置写了却不生效。
            if (storeRegistry != null) {
                Optional<MindStatePort> deploymentDefault = storeRegistry.deploymentDefault();
                if (deploymentDefault.isPresent()) {
                    return deploymentDefault.get();
                }
            }
            return store;
        }
        if (storeRegistry == null) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 声明的心智状态存储在当前环境不可用: "
                            + configuredStore + "（未注册任何存储，装配失败，不做静默回退）");
        }
        // registry.resolve 在未注册时抛出并指明不可用 —— 不回退。
        return storeRegistry.resolve(configuredStore);
    }

    /**
     * 解析维度可见性配置。
     *
     * <p><b>为什么空集合表示「全部可见」</b>：
     * 「配了可见维度」与「配了可见维度但清单为空」是两件事 ——
     * 后者若被读成「什么都不可见」，
     * 一条空配置就会让整条记忆链路静默失效。
     *
     * @param context 能力执行上下文
     * @return 可见维度集合；未配置时为空集合（表示全部可见）
     */
    private static Set<String> resolveVisibleDimensions(CapabilityContext context) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID)
                .get(CONFIG_VISIBLE_DIMENSIONS);
        if (!(configured instanceof Iterable<?> values)) {
            return Set.of();
        }
        Set<String> dimensions = new java.util.LinkedHashSet<>();
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String dimension = String.valueOf(value).trim();
            if (!dimension.isEmpty()) {
                dimensions.add(dimension);
            }
        }
        return Set.copyOf(dimensions);
    }

    /**
     * 判断某维度是否可见。
     *
     * @param dimension 维度标签
     * @return 可见返回 {@code true}
     */
    private boolean dimensionVisible(String dimension) {
        if (visibleDimensions.isEmpty()) {
            // 未配置可见维度 —— 全部可见。
            return true;
        }
        return dimension != null && visibleDimensions.contains(dimension.trim());
    }

    /**
     * 返回当前生效的可见维度集合 —— 空集合表示全部可见。
     *
     * @return 可见维度集合
     */
    public Set<String> visibleDimensions() {
        return visibleDimensions;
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
     * 返回本能力是否已被装配。
     *
     * @return 已装配返回 {@code true}
     */
    public boolean assembled() {
        return assembled;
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
}
