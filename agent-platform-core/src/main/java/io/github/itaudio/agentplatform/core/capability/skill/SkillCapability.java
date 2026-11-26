package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spi.skill.SkillApproval;
import io.github.itaudio.agentplatform.spi.skill.SkillCandidate;
import io.github.itaudio.agentplatform.spi.skill.SkillCandidateStatus;
import io.github.itaudio.agentplatform.spi.skill.SkillDescriptor;
import io.github.itaudio.agentplatform.spi.skill.SkillLoadFailure;
import io.github.itaudio.agentplatform.spi.skill.SkillPromotion;
import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import io.github.itaudio.agentplatform.spi.skill.SkillScanner;
import io.github.itaudio.agentplatform.spi.skill.SkillUsage;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 技能能力（{@code skills}）—— 多来源加载、启用禁用筛选与提示词注入。
 *
 * <p><b>能力自身是入口，不是转发器</b>（Task 4 的教训）：
 * 调用方经本能力的 {@link #availableSkills()} / {@link #invokeSkill(String, String)} /
 * {@link #promote(SkillCandidate)} / {@link #approve(SkillCandidate, SkillApproval)} /
 * {@link #identifyUnused()} 操作技能，不绕到别的门面去测。
 *
 * <p><b>装配期三段流水线</b>：
 * <ol>
 *   <li><b>多来源加载</b> —— 逐个来源加载，失败按配置处置
 *       （{@code onSourceFailure}：阻断装配 / 以其余来源继续）；</li>
 *   <li><b>启用禁用筛选</b> —— 禁用清单优先于启用清单，
 *       同一技能同时在两清单 → <b>装配期报告冲突</b>；</li>
 *   <li><b>提示词注入</b> —— 技能清单注入 {@link PromptPriority#SKILL}（序号 300），
 *       清单只反映<b>实际生效的筛选结果</b>。</li>
 * </ol>
 *
 * <p><b>筛选在装配期完成</b>：可用技能集在 {@link #apply} 时一次性确定，
 * 运行期不再逐次判断 —— 否则「未启用的技能不进可用技能集」就只是约定而非事实。
 *
 * <p><b>来源由配置选择</b>：{@code source} 配置决定启用哪些来源实现；
 * 智能体定义的结构部分不含任何来源标识。
 *
 * <p><b>未声明即不可用</b>：能力实现可能已注册但当前定义未声明它，
 * 此时所有入口抛 {@link IllegalStateException}。
 */
public final class SkillCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "skills";

    /** 配置键：可用技能集条数上限。 */
    public static final String CONFIG_MAX_SKILLS = "maxSkills";

    /** 配置键：启用的来源清单。 */
    public static final String CONFIG_SOURCE = "source";

    /** 配置键：单来源加载失败时的处置策略。 */
    public static final String CONFIG_ON_SOURCE_FAILURE = "onSourceFailure";

    /** 配置键：启用的技能清单。 */
    public static final String CONFIG_ENABLED_SKILLS = "enabledSkills";

    /** 配置键：禁用的技能清单。 */
    public static final String CONFIG_DISABLED_SKILLS = "disabledSkills";

    /** 配置键：是否要求人工审批。 */
    public static final String CONFIG_REQUIRE_APPROVAL = "requireApproval";

    /** 配置键：是否启用安全扫描。 */
    public static final String CONFIG_SCAN_ENABLED = "scanEnabled";

    /** 配置键：长期未使用的判定阈值（天）。 */
    public static final String CONFIG_UNUSED_THRESHOLD_DAYS = "unusedThresholdDays";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code skills} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS = Set.of(
            CONFIG_MAX_SKILLS,
            CONFIG_SOURCE,
            CONFIG_ON_SOURCE_FAILURE,
            CONFIG_ENABLED_SKILLS,
            CONFIG_DISABLED_SKILLS,
            CONFIG_REQUIRE_APPROVAL,
            CONFIG_SCAN_ENABLED,
            CONFIG_UNUSED_THRESHOLD_DAYS);

    /** 来源取值：版本控制仓库。 */
    public static final String SOURCE_GIT = "GIT";

    /** 来源取值：关系型数据库仓库。 */
    public static final String SOURCE_DB = "DB";

    /** 来源取值：内置的文件系统技能目录。 */
    public static final String SOURCE_FILE = "FILE";

    /** 失败处置策略：单来源失败即阻断装配。 */
    public static final String ON_FAILURE_BLOCK = "BLOCK";

    /** 失败处置策略：单来源失败时以其余来源继续。 */
    public static final String ON_FAILURE_CONTINUE = "CONTINUE";

    /** 合法的失败处置策略取值集合。 */
    public static final Set<String> SUPPORTED_FAILURE_POLICIES =
            Set.of(ON_FAILURE_BLOCK, ON_FAILURE_CONTINUE);

    /**
     * 合法的来源取值集合 —— 与 schema 中 {@code skills.source} 的枚举取值同源。
     *
     * <p><b>为什么是三个来源</b>：spec 要求「平台 SHALL 支持从<b>至少三种</b>来源
     * 加载技能：版本控制仓库、关系型数据库仓库」，
     * 而验收场景（5.13）要求「智能体配置了<b>三类</b>技能仓库来源」时
     * 平台从各来源加载并汇总为可用技能集。
     * 因此本实现提供<b>三种</b>内置来源：版本控制仓库（{@code GIT}）、
     * 关系型数据库仓库（{@code DB}）与内置文件目录（{@code FILE}）。
     */
    public static final Set<String> SUPPORTED_SOURCES = Set.of(SOURCE_GIT, SOURCE_DB, SOURCE_FILE);

    /** 默认可用技能集条数上限。 */
    public static final int DEFAULT_MAX_SKILLS = 20;

    /** 默认长期未使用判定阈值（天）。 */
    public static final int DEFAULT_UNUSED_THRESHOLD_DAYS = 30;

    /** 技能来源注册表 —— 来源标识 → 来源实现。 */
    private final SkillRepositoryRegistry repositoryRegistry;

    /**
     * 安全扫描器 —— 可为空（未注入时回退到<b>平台内置的保守扫描器</b>）。
     *
     * <p>注入的扫描器优先；未注入时使用 {@link BuiltinSkillScanner}，
     * 使「扫描通过 → 晋升」在生产中可达。
     */
    private final SkillScanner scanner;

    /**
     * 技能安全扫描器注册表 —— 承载端口桥接后的扫描器。
     *
     * <p>可为空：只有接入端口绑定时才会有内容。
     */
    private final SkillScannerRegistry scannerRegistry;

    /** 时钟。 */
    private final Clock clock;

    /** 本次装配是否声明并装配了本能力。 */
    private volatile boolean assembled;

    /** 本次装配生效的可用技能集。 */
    private volatile List<SkillDescriptor> availableSkills = List.of();

    /** 本次装配生效的来源失败处置策略。 */
    private volatile String failurePolicy = ON_FAILURE_BLOCK;

    /** 本次装配生效的长期未使用阈值。 */
    private volatile Duration unusedThreshold =
            Duration.ofDays(DEFAULT_UNUSED_THRESHOLD_DAYS);

    /** 技能治理服务 —— 扫描闸门 + 审批闸门 + 晋升记录。 */
    private final SkillCuratorService curator;

    /** 使用统计服务 —— 调用次数与最近使用时间。 */
    private final SkillUsageTracker usageTracker;

    /** 本次装配的来源加载失败记录。 */
    private final List<SkillLoadFailure> loadFailures = new ArrayList<>();

    /**
     * 本次装配因 {@code maxSkills} 上限而被<b>截断</b>的技能标识。
     *
     * <p>截断是筛选之后发生的 —— 被截断的技能若不留痕，
     * 用户会以为「启用清单里的技能都在可用集内」，而实际已消失。
     * 该清单让截断事实<b>可识别</b>。
     */
    private final List<String> droppedSkillIds = new ArrayList<>();

    /**
     * 本次装配检测到的<b>启用/禁用清单冲突</b>。
     *
     * <p>冲突在装配期被<b>报告</b>（而非静默忽略）：
     * 冲突技能按「禁用优先」被排除出可用技能集，
     * 冲突清单经 {@link #conflicts()} 对外可见，并经审计出口留痕。
     */
    private volatile Set<String> conflicts = Set.of();

    /** 最近一次装配的上下文 —— 供运行期记录审计。 */
    private volatile CapabilityContext currentContext;

    /**
     * 以给定来源注册表创建。
     *
     * @param repositoryRegistry 来源注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public SkillCapability(SkillRepositoryRegistry repositoryRegistry) {
        this(repositoryRegistry, null, Clock.systemUTC());
    }

    /**
     * 以给定来源注册表、扫描器与时钟创建。
     *
     * @param repositoryRegistry 来源注册表；不可为 {@code null}
     * @param scanner             安全扫描器；可为空（此时回退到平台内置的保守扫描器）
     * @param clock               时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public SkillCapability(
            SkillRepositoryRegistry repositoryRegistry, SkillScanner scanner, Clock clock) {
        this(repositoryRegistry, scanner, null, clock);
    }

    /**
     * 以给定来源注册表、扫描器、扫描器注册表与时钟创建。
     *
     * <p><b>为什么多了扫描器注册表</b>：
     * {@code security.threat} 端口的实现经<b>契约桥接</b>后
     * 成为一个 {@link SkillScanner}，落在扫描器注册表上 ——
     * 能力装配期从那里取出实际生效的扫描器。
     * 注册表为空表示未接入端口绑定，
     * 此时扫描器仍由构造注入或平台内置保守扫描器提供 ——
     * 既有行为完全不变。
     *
     * @param repositoryRegistry 来源注册表；不可为 {@code null}
     * @param scanner             安全扫描器；可为空（此时回退到平台内置的保守扫描器）
     * @param scannerRegistry     安全扫描器注册表；可为空（此时不支持端口桥接的扫描器）
     * @param clock               时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public SkillCapability(
            SkillRepositoryRegistry repositoryRegistry,
            SkillScanner scanner,
            SkillScannerRegistry scannerRegistry,
            Clock clock) {
        if (repositoryRegistry == null) {
            throw new IllegalArgumentException("技能来源注册表不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.repositoryRegistry = repositoryRegistry;
        this.scanner = scanner;
        this.scannerRegistry = scannerRegistry;
        this.clock = clock;
        this.curator = new SkillCuratorService(scanner, clock, false);
        this.usageTracker = new SkillUsageTracker(clock);
    }

    // ---- 能力入口 -------------------------------------------------------------------

    /**
     * 返回本次装配生效的<b>可用技能集</b>。
     *
     * <p>它<b>恰为</b>筛选结果：未在启用清单内的技能不在其中，
     * 被禁用的技能也不在其中。
     *
     * @return 可用技能集的不可变副本
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<SkillDescriptor> availableSkills() {
        requireAssembled();
        return availableSkills;
    }

    /**
     * 调用一个可用技能 —— <b>记录调用次数与最近使用时间</b>。
     *
     * <p><b>只有可用技能集内的技能可被调用</b>：
     * 不在可用技能集内的技能调用被拒绝 ——
     * 否则「未启用的技能不进可用技能集」就只是清单上的说法。
     *
     * @param skillId 技能标识；不可为空白
     * @param input   调用入参；可为空串
     * @return 被调用技能的内容（技能正文）；技能无正文时返回空串
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 技能标识为空白，或该技能不在可用技能集内时抛出
     */
    public String invokeSkill(String skillId, String input) {
        requireAssembled();
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        SkillDescriptor target = null;
        for (SkillDescriptor descriptor : availableSkills) {
            if (descriptor.id().equals(skillId)) {
                target = descriptor;
                break;
            }
        }
        if (target == null) {
            throw new IllegalArgumentException(
                    "技能 " + skillId + " 不在本次装配的可用技能集内，拒绝调用");
        }
        // 调用次数加一、最近使用时间更新为此刻。
        usageTracker.recordUsage(skillId);
        return target.content();
    }

    /**
     * 返回某技能的使用统计 —— 调用次数与最近使用时间。
     *
     * @param skillId 技能标识；不可为空白
     * @return 使用统计
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public SkillUsage usageOf(String skillId) {
        requireAssembled();
        return usageTracker.usageOf(skillId);
    }

    /**
     * 识别<b>长期未使用</b>的技能 —— 可被下线的技能识别。
     *
     * <p>判据为「距今超过 {@code unusedThresholdDays} 未被调用」；
     * 从未被调用过的技能同样算长期未使用。
     *
     * @return 长期未使用的技能标识列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<String> identifyUnused() {
        requireAssembled();
        List<String> candidates = new ArrayList<>();
        for (SkillDescriptor descriptor : availableSkills) {
            candidates.add(descriptor.id());
        }
        return usageTracker.identifyUnused(candidates, unusedThreshold);
    }

    /**
     * 把一个长期未使用的技能<b>下线</b>。
     *
     * <p><b>下线后该技能不再出现在可用技能集内</b>，
     * 其使用统计一并清理。
     *
     * @param skillId 技能标识；不可为空白
     * @return 是否确实下线了一个技能
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 技能标识为空白时抛出
     */
    public boolean takeOffline(String skillId) {
        requireAssembled();
        if (skillId == null || skillId.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        List<SkillDescriptor> remaining = new ArrayList<>();
        boolean removed = false;
        for (SkillDescriptor descriptor : availableSkills) {
            if (descriptor.id().equals(skillId)) {
                removed = true;
                continue;
            }
            remaining.add(descriptor);
        }
        if (removed) {
            availableSkills = List.copyOf(remaining);
            usageTracker.remove(skillId);
        }
        return removed;
    }

    /**
     * 晋升一个候选技能 —— <b>安全扫描闸门 + 人工审批闸门</b>。
     *
     * <p>扫描未通过的候选<b>不晋升</b>；待审批的候选<b>不晋升</b>，
     * 二者都不进入可用技能集。
     *
     * @param candidate 候选技能；不可为 {@code null}
     * @return 晋升记录（含来源、扫描结论、时间、审批人与审批时间）
     * @throws IllegalStateException 本能力未被装配，或未提供安全扫描器时抛出
     * @throws IllegalArgumentException 候选为 {@code null} 时抛出
     */
    public SkillPromotion promote(SkillCandidate candidate) {
        requireAssembled();
        return curator.promote(candidate);
    }

    /**
     * 记录一次人工审批结论 —— <b>审批闸门</b>。
     *
     * <p>审批通过后该候选技能<b>进入可用技能集</b>；
     * 审批拒绝后<b>不进入</b>。
     *
     * @param candidate 候选技能；不可为 {@code null}
     * @param approval  审批结论（含审批人与时间）；不可为 {@code null}
     * @return 审批后的晋升记录
     * @throws IllegalStateException 本能力未被装配时抛出
     * @throws IllegalArgumentException 参数非法或候选不处于待审批状态时抛出
     */
    public SkillPromotion approve(SkillCandidate candidate, SkillApproval approval) {
        requireAssembled();
        SkillPromotion promotion = curator.approve(candidate, approval);
        if (promotion.promoted()) {
            addToAvailableSkills(candidate.descriptor());
        }
        return promotion;
    }

    /**
     * 返回全部晋升记录。
     *
     * @return 晋升记录的不可变副本
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<SkillPromotion> promotions() {
        requireAssembled();
        return curator.promotions();
    }

    /**
     * 返回候选技能的当前治理状态。
     *
     * @param skillId 技能标识；不可为空白
     * @return 当前状态；从未处理过时返回 {@code null}
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public SkillCandidateStatus statusOf(String skillId) {
        requireAssembled();
        return curator.statusOf(skillId);
    }

    /**
     * 返回本次装配的<b>来源加载失败记录</b>。
     *
     * <p>spec 要求「加载某个来源失败时，平台 SHALL 记录失败」——
     * 即使按配置选择「以其余来源继续」，失败也必须有痕迹。
     *
     * @return 失败记录的不可变副本
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<SkillLoadFailure> loadFailures() {
        requireAssembled();
        synchronized (loadFailures) {
            return List.copyOf(loadFailures);
        }
    }

    /**
     * 返回本次装配因 {@code maxSkills} 上限而被<b>截断</b>的技能标识。
     *
     * <p>截断发生在筛选之后 —— 被丢弃的技能<b>可被识别</b>，
     * 而不是静默消失。
     *
     * @return 被截断的技能标识列表；无截断时返回空列表
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public List<String> droppedSkills() {
        requireAssembled();
        synchronized (droppedSkillIds) {
            return List.copyOf(droppedSkillIds);
        }
    }

    /**
     * 返回本次装配检测到的<b>启用/禁用清单冲突</b>。
     *
     * <p>spec 要求「同一技能同时出现在启用清单与禁用清单 →
     * 该技能不进入可用技能集 <b>AND</b> 该冲突在装配期被报告」。
     * 本方法让该报告<b>可定位</b> —— 不是一句日志，而是可断言的结构化事实。
     *
     * @return 冲突的技能标识集合；无冲突时返回空集合
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public Set<String> conflicts() {
        requireAssembled();
        return conflicts;
    }

    // ---- 能力契约 -------------------------------------------------------------------

    @Override
    public String id() {
        return CAPABILITY_ID;
    }

    @Override
    public Set<String> effectiveConfigKeys() {
        return EFFECTIVE_CONFIG_KEYS;
    }

    @Override
    public void onAssemblyStart() {
        // 每次装配开始前回到「未装配」态 ——
        // 能力实例长期存活，不重置会让上一次被声明过的技能层保留可用入口。
        this.assembled = false;
        this.availableSkills = List.of();
        this.currentContext = null;
        synchronized (loadFailures) {
            loadFailures.clear();
        }
        synchronized (droppedSkillIds) {
            droppedSkillIds.clear();
        }
    }

    @Override
    public void validate(CapabilityContext context) {
        Integer maxSkills = CapabilityConfigs.optionalIntValue(context, CAPABILITY_ID, CONFIG_MAX_SKILLS);
        if (maxSkills != null && maxSkills <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_SKILLS + " 必须为正整数");
        }
        Integer thresholdDays = CapabilityConfigs.optionalIntValue(
                context, CAPABILITY_ID, CONFIG_UNUSED_THRESHOLD_DAYS);
        if (thresholdDays != null && thresholdDays <= 0) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_UNUSED_THRESHOLD_DAYS
                            + " 必须为正整数");
        }
        String policy = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_ON_SOURCE_FAILURE, ON_FAILURE_BLOCK);
        if (!SUPPORTED_FAILURE_POLICIES.contains(policy)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_ON_SOURCE_FAILURE + " 只支持 "
                            + SUPPORTED_FAILURE_POLICIES + "，收到: " + policy);
        }
        List<String> sources = readStringList(context, CONFIG_SOURCE);
        for (String source : sources) {
            if (!SUPPORTED_SOURCES.contains(source)) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_SOURCE + " 只支持 "
                                + SUPPORTED_SOURCES + "，收到: " + source);
            }
        }
        // 启用清单与禁用清单的冲突<b>不阻断装配</b>：spec 要求
        // 「该技能不进入可用技能集 <b>AND</b> 该冲突在装配期被报告」——
        // 装配期必须照常产出可用技能集（冲突技能被排除），
        // 同时把冲突<b>报告</b>出来。
        // 若改成抛异常，可用技能集根本不会被产出，
        // 「该技能不进入可用技能集」就只靠装配失败来达成 ——
        // 那是回避而非满足场景。
        // 冲突清单经 {@link #conflicts()} 对外可见，
        // 并经审计出口留痕 —— 报告是可定位的，而非静默。
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        // 上下文先落位 —— 装配期的任何留痕（来源加载失败等）都要经它写出，
        // 否则失败记录只在内存里，审计出口永远拿不到。
        this.currentContext = context;
        // ① 多来源加载
        List<SkillDescriptor> loaded = loadFromConfiguredSources(context);
        // ② 启用禁用筛选（装配期一次性完成）
        List<SkillDescriptor> filtered = filter(loaded, context);
        // ③ 条数上限 —— 截断时必须记录被丢弃的技能，不静默丢弃。
        int maxSkills = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_MAX_SKILLS, DEFAULT_MAX_SKILLS);
        if (filtered.size() > maxSkills) {
            List<SkillDescriptor> dropped = filtered.subList(maxSkills, filtered.size());
            filtered = new ArrayList<>(filtered.subList(0, maxSkills));
            recordDroppedSkills(context, dropped, maxSkills);
        }
        this.availableSkills = List.copyOf(filtered);
        this.failurePolicy = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_ON_SOURCE_FAILURE, ON_FAILURE_BLOCK);
        int thresholdDays = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_UNUSED_THRESHOLD_DAYS, DEFAULT_UNUSED_THRESHOLD_DAYS);
        this.unusedThreshold = Duration.ofDays(thresholdDays);
        // ④ 启用/禁用清单的冲突在装配期<b>报告</b>（不阻断装配）。
        Set<String> detectedConflicts = conflictingSkills(context);
        this.conflicts = Set.copyOf(detectedConflicts);
        if (!detectedConflicts.isEmpty()) {
            context.audit().record(
                    "skills.filter.conflict",
                    "能力 " + CAPABILITY_ID + " 的启用清单与禁用清单存在冲突: " + detectedConflicts
                            + "（冲突技能已按「禁用优先」排除，不进入可用技能集）");
        }
        // ⑤ 治理闸门的配置在装配期生效 —— requireApproval / scanEnabled 真正接线。
        this.curator.configure(
                scannerFor(context), approvalRequired(context));
        this.assembled = true;

        // ⑥ 技能清单注入 SKILL 优先级位置 —— 只反映实际生效的筛选结果。
        contributeSkillManifest(context);
    }

    /**
     * 记录因 {@code maxSkills} 上限而被截断的技能。
     *
     * <p><b>为什么必须记录</b>：截断是<b>筛选之后</b>发生的，
     * 若被丢弃的技能不留任何痕迹，用户会以为「启用清单里的三个技能都在」，
     * 而实际第三个已消失 —— 那是静默丢弃，不是可识别的行为。
     *
     * @param context   能力执行上下文
     * @param dropped   被截断的技能
     * @param maxSkills 生效的条数上限
     */
    private void recordDroppedSkills(
            CapabilityContext context, List<SkillDescriptor> dropped, int maxSkills) {
        List<String> droppedIds = dropped.stream()
                .map(SkillDescriptor::id)
                .toList();
        synchronized (droppedSkillIds) {
            droppedSkillIds.clear();
            droppedSkillIds.addAll(droppedIds);
        }
        context.audit().record(
                "skills.truncated",
                "能力 " + CAPABILITY_ID + " 的可用技能集超出上限 " + maxSkills
                        + "，以下技能被截断（已记录，不静默丢弃）: " + droppedIds);
    }

    /**
     * 读取「是否要求人工审批」的配置。
     *
     * @param context 能力执行上下文
     * @return 要求人工审批返回 {@code true}
     */
    private static boolean approvalRequired(CapabilityContext context) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_REQUIRE_APPROVAL);
        if (configured instanceof Boolean value) {
            return value;
        }
        if (configured instanceof String text) {
            return Boolean.parseBoolean(text.trim());
        }
        return false;
    }

    /**
     * 读取「是否启用安全扫描」的配置并解析生效的扫描器。
     *
     * <p><b>三态语义（可观测差异）</b>：
     * <ul>
     *   <li>{@code scanEnabled=true} → 使用注入的扫描器；未注入时回退到
     *       <b>平台内置的保守扫描器</b>（{@link BuiltinSkillScanner}）——
     *       否则「扫描通过 → 晋升」在生产中永不可达；</li>
     *   <li>{@code scanEnabled=false} → <b>显式跳过扫描</b>，
     *       晋升入口给出「扫描已关闭」的可定位错误 ——
     *       与「未提供扫描器」的错误信息<b>可区分</b>；</li>
     *   <li>未配置 → 缺省为<b>开启</b>（安全默认）。</li>
     * </ul>
     *
     * @param context 能力执行上下文
     * @return 生效的扫描器；扫描被显式关闭时返回 {@code null}
     */
    private SkillScanner scannerFor(CapabilityContext context) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_SCAN_ENABLED);
        boolean scanEnabled;
        if (configured instanceof Boolean value) {
            scanEnabled = value;
        } else if (configured instanceof String text) {
            scanEnabled = Boolean.parseBoolean(text.trim());
        } else {
            scanEnabled = true;
        }
        if (!scanEnabled) {
            return null;
        }
        // 端口桥接的扫描器优先 —— 部署侧选定了威胁扫描端口实现时，
        // 那个实现才是实际生效的扫描器。
        // 未接入端口绑定时，登记表为空，行为与既有完全一致。
        if (scannerRegistry != null) {
            Optional<SkillScanner> bridged = scannerRegistry.deploymentDefault();
            if (bridged.isPresent()) {
                return bridged.get();
            }
        }
        // 未注入扫描器时回退到平台内置的保守扫描器 ——
        // 让「扫描通过 → 晋升」在生产中可达，而不是永远因缺少扫描器而失败。
        return scanner != null ? scanner : new BuiltinSkillScanner();
    }

    // ---- 内部实现 -------------------------------------------------------------------

    /**
     * 从配置指定的来源加载技能。
     *
     * <p><b>失败处置</b>：单个来源加载失败时，
     * <ul>
     *   <li>失败<b>必定被记录</b>（{@link #loadFailures}）；</li>
     *   <li>策略为 {@code BLOCK} → <b>阻断装配</b>，抛可定位异常；</li>
     *   <li>策略为 {@code CONTINUE} → 以其余来源继续，失败来源被跳过。</li>
     * </ul>
     * SHALL NOT 静默忽略。
     *
     * @param context 能力执行上下文
     * @return 加载到的技能列表
     * @throws IllegalStateException 策略为 BLOCK 且某来源加载失败时抛出
     */
    private List<SkillDescriptor> loadFromConfiguredSources(CapabilityContext context) {
        List<String> configuredSources = readStringList(context, CONFIG_SOURCE);
        String policy = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_ON_SOURCE_FAILURE, ON_FAILURE_BLOCK);
        List<SkillDescriptor> loaded = new ArrayList<>();
        // 同一技能标识在多个来源出现时保留先加载到的（先声明者优先）——
        // 避免可用技能集里出现同一技能的重复副本。
        Set<String> seenSkillIds = new LinkedHashSet<>();

        for (String sourceId : configuredSources) {
            SkillRepository repository = repositoryRegistry.find(sourceId).orElse(null);
            if (repository == null) {
                // 未注册的来源 —— 装配期失败并指明来源不可用，不静默回退。
                throw new IllegalStateException(
                        "能力 " + CAPABILITY_ID + " 声明的技能来源在当前环境不可用: " + sourceId
                                + "（未注册任何来源实现，装配失败，不做静默回退）");
            }
            try {
                List<SkillDescriptor> skills = repository.load();
                if (skills == null) {
                    throw new SkillRepository.SkillRepositoryException(
                            "技能来源返回了 null 技能列表: " + sourceId);
                }
                for (SkillDescriptor descriptor : skills) {
                    if (descriptor == null) {
                        continue;
                    }
                    if (seenSkillIds.add(descriptor.id())) {
                        loaded.add(descriptor);
                    }
                }
            } catch (RuntimeException failure) {
                recordLoadFailure(context, sourceId, failure);
                if (ON_FAILURE_BLOCK.equals(policy)) {
                    throw new IllegalStateException(
                            "能力 " + CAPABILITY_ID + " 的技能来源加载失败: " + sourceId
                                    + "（处置策略为 " + ON_FAILURE_BLOCK + "，阻断装配）: "
                                    + failure.getMessage(),
                            failure);
                }
                // CONTINUE —— 跳过该来源，以其余来源继续。失败已被记录。
                continue;
            }
        }
        return loaded;
    }

    /**
     * 记录一次来源加载失败。
     *
     * <p><b>为什么直接接收上下文</b>：装配期的失败发生在
     * {@link #apply(CapabilityContext, AgentBuilder)} 的<b>最前段</b>，
     * 依赖实例字段 {@code currentContext} 会出现时序错 ——
     * 字段尚未赋值时失败记录就写不出审计痕迹，
     * 表现为「失败被记录在内存里，却从不出现在审计出口」。
     *
     * @param context 能力执行上下文
     * @param sourceId 来源标识
     * @param failure  失败原因
     */
    private void recordLoadFailure(
            CapabilityContext context, String sourceId, RuntimeException failure) {
        String reason = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
        synchronized (loadFailures) {
            loadFailures.add(new SkillLoadFailure(sourceId, reason));
        }
        if (context != null) {
            context.audit().record(
                    "skills.load.failed",
                    "技能来源 " + sourceId + " 加载失败: " + reason);
        }
    }

    /**
     * 按启用清单与禁用清单筛选技能 —— <b>禁用清单优先于启用清单</b>。
     *
     * <p><b>筛选口径</b>：
     * <ul>
     *   <li>配置了启用清单（键存在）→ 只有清单内的技能进入可用技能集；
     *       <b>显式配置空清单</b>意味着「一个技能都不要」——
     *       它与「未配置启用清单」<b>可区分</b>；</li>
     *   <li>禁用清单内的技能<b>一律</b>不进入（优先于启用清单）；</li>
     *   <li>未配置启用清单（键不存在）→ 全部加载到的技能进入可用技能集（除被禁用的）。</li>
     * </ul>
     *
     * @param loaded  加载到的技能
     * @param context 能力执行上下文
     * @return 筛选后的技能列表
     */
    private List<SkillDescriptor> filter(List<SkillDescriptor> loaded, CapabilityContext context) {
        Map<String, Object> config = CapabilityConfigs.of(context, CAPABILITY_ID);
        // 「键存在」与「键不存在」必须可区分 ——
        // 显式配置空清单 = 「一个技能都不要」，未配置 = 「不限制」。
        boolean enabledListConfigured = config.containsKey(CONFIG_ENABLED_SKILLS);
        Set<String> enabledSet = enabledListConfigured
                ? new LinkedHashSet<>(readStringList(context, CONFIG_ENABLED_SKILLS))
                : null;
        Set<String> disabledSet = new LinkedHashSet<>(readStringList(context, CONFIG_DISABLED_SKILLS));

        List<SkillDescriptor> filtered = new ArrayList<>();
        for (SkillDescriptor descriptor : loaded) {
            // 禁用优先于启用 —— 禁用清单一律否决。
            if (disabledSet.contains(descriptor.id())) {
                continue;
            }
            // 配置了启用清单时，未在清单内的技能不进入可用技能集。
            if (enabledSet != null && !enabledSet.contains(descriptor.id())) {
                continue;
            }
            filtered.add(descriptor);
        }
        return filtered;
    }

    /**
     * 把可用技能集贡献为 {@link PromptPriority#SKILL} 优先级的提示词片段。
     *
     * <p><b>清单只反映实际生效的筛选结果</b> ——
     * 被禁用或未被启用的技能不出现在清单中。
     *
     * @param context 能力执行上下文
     */
    private void contributeSkillManifest(CapabilityContext context) {
        List<SkillDescriptor> skills = availableSkills;
        if (skills.isEmpty()) {
            // 无可用技能 → 不贡献片段 —— 提示词里不留任何痕迹。
            return;
        }
        StringBuilder manifest = new StringBuilder("可用技能清单（")
                .append(skills.size())
                .append(" 项）:");
        for (SkillDescriptor descriptor : skills) {
            manifest.append("\n- ")
                    .append(descriptor.name())
                    .append("（")
                    .append(descriptor.id())
                    .append("）: ")
                    .append(descriptor.description());
        }
        context.contributePrompt(PromptPriority.SKILL, manifest.toString());
    }

    /**
     * 把一个技能加入可用技能集 —— 审批通过后生效。
     *
     * <p><b>去重</b>：同一技能标识已在集内时不重复添加。
     *
     * @param descriptor 技能描述
     */
    private void addToAvailableSkills(SkillDescriptor descriptor) {
        List<SkillDescriptor> current = new ArrayList<>(availableSkills);
        for (SkillDescriptor existing : current) {
            if (existing.id().equals(descriptor.id())) {
                return;
            }
        }
        current.add(descriptor);
        availableSkills = List.copyOf(current);
    }

    /**
     * 找出同时出现在启用清单与禁用清单中的技能。
     *
     * @param context 能力执行上下文
     * @return 冲突的技能标识集合；无冲突时返回空集合
     */
    private Set<String> conflictingSkills(CapabilityContext context) {
        Set<String> enabled = new LinkedHashSet<>(readStringList(context, CONFIG_ENABLED_SKILLS));
        Set<String> disabled = new LinkedHashSet<>(readStringList(context, CONFIG_DISABLED_SKILLS));
        Set<String> conflicts = new LinkedHashSet<>(enabled);
        conflicts.retainAll(disabled);
        return conflicts;
    }

    /**
     * 从配置读取一个字符串列表。
     *
     * @param context 能力执行上下文
     * @param key     配置键
     * @return 字符串列表；未配置时返回空列表
     */
    private static List<String> readStringList(CapabilityContext context, String key) {
        Object configured = CapabilityConfigs.of(context, CAPABILITY_ID).get(key);
        if (!(configured instanceof List<?> values)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object value : values) {
            if (value == null) {
                continue;
            }
            String text = String.valueOf(value).trim();
            if (!text.isEmpty() && !result.contains(text)) {
                result.add(text);
            }
        }
        return List.copyOf(result);
    }

    /**
     * 返回本次装配生效的来源失败处置策略。
     *
     * @return 失败处置策略
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public String failurePolicy() {
        requireAssembled();
        return failurePolicy;
    }

    /**
     * 返回本次装配生效的长期未使用判定阈值。
     *
     * @return 判定阈值
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public Duration unusedThreshold() {
        requireAssembled();
        return unusedThreshold;
    }

    /**
     * 返回本能力持有的技能治理服务。
     *
     * @return 技能治理服务
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    public SkillCuratorService curator() {
        requireAssembled();
        return curator;
    }

    /**
     * 断言本能力已被装配（定义声明了它）。
     *
     * @throws IllegalStateException 本能力未被装配时抛出
     */
    private void requireAssembled() {
        if (!assembled) {
            throw new IllegalStateException(
                    "能力 " + CAPABILITY_ID + " 未被装配：当前定义未声明该能力，"
                            + "不得产生任何技能行为");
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
}
