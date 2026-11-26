package io.github.itaudio.agentplatform.core.capability.multiagent;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import io.github.itaudio.agentplatform.spi.capability.SubAgentTraceSink;
import io.github.itaudio.agentplatform.spi.prompt.PromptPriority;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.SubAgentSpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 多智能体能力（{@code multiagent}）—— 父智能体把任务拆解并派发给子智能体。
 *
 * <p><b>本能力解决的问题</b>：能力标识契约全表（14 项）中，{@code multiagent}
 * 曾长期处于「<b>已登记但无任何实现</b>」的状态 ——
 * 智能体定义能写 {@code subAgents} 段落、spec 层能解析能校验，
 * 但装配期立刻抛「能力未注册」。本能力把这条断层接上，
 * 并让三个配置键<b>真实生效</b>（此前它们配了不改变任何行为）。
 *
 * <p><b>三个配置键的语义</b>（见 design.md D3）：
 * <table border="1">
 *   <caption>配置键与生效方式</caption>
 *   <tr><th>键</th><th>语义</th><th>生效方式</th></tr>
 *   <tr><td>{@code maxDepth}</td><td>递归拆分深度上限</td>
 *       <td>装配期校验，超限拒绝</td></tr>
 *   <tr><td>{@code maxAgents}</td><td>子智能体数量上限</td>
 *       <td>装配期校验，超限拒绝</td></tr>
 *   <tr><td>{@code strategy}</td><td>编排策略</td>
 *       <td>决定提示词中的编排说明</td></tr>
 * </table>
 *
 * <p><b>关于 {@code maxDepth} 的诚实边界</b>：框架侧的
 * {@code SubagentDeclaration.Builder#maxIters(int)} 限制的是
 * <b>单个智能体的自我迭代次数</b>，<b>不是</b>「子智能体再向下拆分」的深度。
 * 真正的递归拆分要求子智能体自身也是主智能体并携带自己的 {@code subAgents} 声明 ——
 * 本期只做<b>一层</b>子智能体（父 → 子）。因此 {@code maxDepth > 1} 时
 * <b>装配期直接拒绝</b>并给出可定位消息，而不是配一个不生效的键。
 *
 * <p><b>权限继承只收紧不放宽</b>：子智能体声明的工具必须是父智能体
 * 已知工具的<b>子集</b>。声明了父级没有的工具时装配期拒绝 ——
 * 这是本能力中<b>安全风险最高的一处</b>，详见
 * {@link #validatePermissionInheritance(AgentSpec, List)}.
 *
 * <p><b>提示词</b>：贡献「有哪些协作者可用 + 如何派发」的片段，
 * 优先级为 {@link PromptPriority#SUBAGENT}（350）——
 * 排在技能（300）之后、工作记忆（400）之前。
 *
 * <p><b>职责边界</b>：不重复实现子任务的<b>执行</b> ——
 * 子智能体的实际派发由框架的子智能体中间件完成。
 * 子任务<b>留痕</b>则由 adapter 侧的中间件把「派发动作」翻译成
 * 「哪个运行派了哪个子智能体」这一事实，投递到平台既有的
 * {@code core...tracing.SessionEventStream} 通道（按 runId 隔离），
 * 见 design.md D5。留痕出口由构造注入（{@link #MultiAgentCapability(SubAgentTraceSink)}）——
 * 装配上下文不持有运行期的会话事件流。
 *
 * <p><b>本期留痕的诚实边界</b>：只留痕「<b>发起</b>子智能体调用」
 * （即框架的 {@code agent_spawn} / {@code agent_send} 工具调用）。
 * 「调用结束」的留痕需要订阅框架的完整事件流，
 * 而平台运行期调用走 {@code AgentInvoker} 端口（默认实现尚未落地），
 * 本期无法端到端验证 —— 已登记为遗留项。
 */
public final class MultiAgentCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "multiagent";

    /** 配置键：递归拆分深度上限。 */
    public static final String CONFIG_MAX_DEPTH = "maxDepth";

    /** 配置键：子智能体数量上限。 */
    public static final String CONFIG_MAX_AGENTS = "maxAgents";

    /** 配置键：编排策略。 */
    public static final String CONFIG_STRATEGY = "strategy";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code multiagent} 的键一一对应。
     *
     * <p>三个键<b>全部真实生效</b>，没有任何一个停留在「登记但无生效对象」的状态。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS =
            Set.of(CONFIG_MAX_DEPTH, CONFIG_MAX_AGENTS, CONFIG_STRATEGY);

    /** 默认递归深度上限 —— 本期只支持一层子智能体。 */
    public static final int DEFAULT_MAX_DEPTH = 1;

    /** 本期支持的唯一递归深度 —— 子智能体不可再向下拆分。 */
    public static final int SUPPORTED_MAX_DEPTH = 1;

    /** 默认子智能体数量上限。 */
    public static final int DEFAULT_MAX_AGENTS = 8;

    /** 编排策略取值：顺序编排。 */
    public static final String STRATEGY_SEQUENTIAL = "SEQUENTIAL";

    /** 编排策略取值：并行编排。 */
    public static final String STRATEGY_PARALLEL = "PARALLEL";

    /** 编排策略取值：层级编排。 */
    public static final String STRATEGY_HIERARCHICAL = "HIERARCHICAL";

    /** 编排策略的合法取值集合。 */
    public static final Set<String> STRATEGY_VALUES =
            Set.of(STRATEGY_SEQUENTIAL, STRATEGY_PARALLEL, STRATEGY_HIERARCHICAL);

    /**
     * 子智能体调用留痕出口；未注入时为 {@code null}（运行期不留痕）。
     *
     * <p><b>为什么由构造注入而非装配期从上下文取</b>：
     * 留痕的落点是平台既有的会话事件流 —— 那是<b>运行期</b>的通道，
     * 装配上下文（{@code CapabilityContext}）并不持有它。
     * 由构造注入让「装配期接线」与「运行期落点」各自归位，
     * 也让「不注入就不留痕」成为默认的加法语义。
     */
    private final SubAgentTraceSink traceSink;

    /**
     * 构造能力 —— 运行期不留痕。
     *
     * <p><b>默认无留痕是安全的</b>：不注入出口意味着不挂载留痕中间件，
     * 运行期零开销；装配与提示词行为完全不变。
     */
    public MultiAgentCapability() {
        this(null);
    }

    /**
     * 构造能力 —— 指定子智能体调用留痕出口。
     *
     * @param traceSink 留痕出口；可为 {@code null}（运行期不留痕）
     */
    public MultiAgentCapability(SubAgentTraceSink traceSink) {
        this.traceSink = traceSink;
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
        validateConfig(context);

        AgentSpec spec = context.spec();
        List<SubAgentSpec> subAgents = spec == null ? List.of() : spec.subAgents();
        int maxAgents = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_MAX_AGENTS, DEFAULT_MAX_AGENTS);
        if (subAgents.size() > maxAgents) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 声明的子智能体数量 " + subAgents.size()
                            + " 超过上限 " + maxAgents);
        }
        validatePermissionInheritance(spec, subAgents);
    }

    /**
     * 校验三个配置键的取值合法性。
     *
     * <p><b>为什么单独提取</b>：{@link #validate(CapabilityContext)} 同时承担
     * 「配置合法性」「数量上限」「权限继承」三件事，混在一起会让错误定位困难。
     * 这里只管配置键本身，配置不合法时直接拒绝装配 ——
     * 不允许「配了一个不生效的键」悄悄通过。
     *
     * @param context 能力执行上下文
     * @throws IllegalArgumentException 任一配置键取值非法时抛出
     */
    private static void validateConfig(CapabilityContext context) {
        int maxDepth = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_MAX_DEPTH, DEFAULT_MAX_DEPTH);
        int maxAgents = CapabilityConfigs.intValue(
                context, CAPABILITY_ID, CONFIG_MAX_AGENTS, DEFAULT_MAX_AGENTS);
        String strategy = CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_STRATEGY, STRATEGY_SEQUENTIAL);

        if (maxDepth < 1) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_DEPTH + " 必须为正数: " + maxDepth);
        }
        if (maxDepth > SUPPORTED_MAX_DEPTH) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_DEPTH + " = " + maxDepth
                            + " 超出本期支持范围（当前只支持一层子智能体，即 " + SUPPORTED_MAX_DEPTH
                            + "）。请改为 " + SUPPORTED_MAX_DEPTH
                            + "，或另起变更实现递归拆分。");
        }
        if (maxAgents < 1) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_MAX_AGENTS + " 必须为正数: " + maxAgents);
        }
        parseStrategy(strategy);
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        AgentSpec spec = context.spec();
        List<SubAgentSpec> subAgents = spec == null ? List.of() : spec.subAgents();
        if (subAgents.isEmpty()) {
            // 无子智能体声明 —— 不产生任何副作用（能力是加法的，默认全关）。
            return;
        }

        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);
        platformBuilder.subagents(toPlatformDeclarations(subAgents));

        // 留痕出口的登记在子智能体登记之后 ——
        // 「派发已发生」这件事只有在确有子智能体可派时才有意义。
        if (traceSink != null) {
            platformBuilder.subAgentTraceSink(traceSink);
        }

        String strategy = parseStrategy(CapabilityConfigs.stringValue(
                context, CAPABILITY_ID, CONFIG_STRATEGY, STRATEGY_SEQUENTIAL));
        contributeSubAgentManifest(context, subAgents, strategy);
    }

    /**
     * 把 spec 层的子智能体声明翻译成平台契约。
     *
     * <p><b>翻译点在此而非 adapter</b>：spec 的 {@code SubAgentSpec} 与
     * spi 的 {@code SubAgentDeclaration} 都是平台类型，翻译不涉及框架 ——
     * adapter 只负责「平台契约 → 框架声明」那一步。
     *
     * @param subAgents spec 层子智能体声明清单
     * @return 平台契约清单
     */
    private static List<SubAgentDeclaration> toPlatformDeclarations(List<SubAgentSpec> subAgents) {
        List<SubAgentDeclaration> declarations = new ArrayList<>(subAgents.size());
        for (SubAgentSpec subAgent : subAgents) {
            declarations.add(new SubAgentDeclaration(
                    subAgent.name(),
                    subAgent.description(),
                    subAgent.ref(),
                    subAgent.capabilities(),
                    subAgent.tools(),
                    subAgent.isExposeToUser(),
                    subAgent.maxIters(),
                    // 平台侧恒为继承父级权限 —— 「不继承」等价于「放宽」，
                    // 与「子智能体不得获得父智能体没有的工具权限」的治理要求冲突。
                    true));
        }
        return List.copyOf(declarations);
    }

    /**
     * 校验子智能体的权限继承 —— <b>只收紧不放宽</b>。
     *
     * <p><b>校验依据</b>：父智能体声明的工具清单（{@code spec.tools()}），
     * 加上权限能力已知的工具清单。二者的并集构成「父级已知工具」——
     * 子智能体声明的工具必须是它的子集。
     *
     * <p><b>父级已知工具为空时</b>：子智能体声明了<b>任何</b>工具都拒绝 ——
     * 父级一个工具都没有，意味着子智能体声明的工具全部是「父级不具备的工具」。
     * 这与 spec 中「声明了父智能体不具备的工具时 SHALL 在装配期被拒绝，
     * SHALL NOT 放行」一致。
     *
     * <p><b>已知边界（本期不修）</b>：MCP 工具只在 {@code permission} 能力的
     * {@code knownTools} 里。父级用了 MCP 工具却没声明 {@code permission} 能力时，
     * 子智能体声明该 MCP 工具会被<b>误拒</b>。修它需要打通 MCP 工具清单来源，
     * 属后续变更 —— 已登记为遗留项。
     *
     * @param spec      智能体定义
     * @param subAgents 子智能体声明清单
     * @throws IllegalArgumentException 子智能体声明了父级不具备的工具时抛出
     */
    private static void validatePermissionInheritance(AgentSpec spec, List<SubAgentSpec> subAgents) {
        if (spec == null) {
            return;
        }
        Set<String> parentTools = parentKnownTools(spec);
        for (SubAgentSpec subAgent : subAgents) {
            if (!subAgent.hasTools()) {
                // 未声明额外工具 —— 子智能体只用父级授权，不构成放宽。
                continue;
            }
            if (parentTools.isEmpty()) {
                throw new IllegalArgumentException(
                        "子智能体 " + subAgent.name() + " 声明的工具 " + subAgent.tools()
                                + " 不在父智能体的已知工具清单内 —— 子智能体的权限只能收紧不能放宽。"
                                + "父智能体未声明任何已知工具，因此子智能体不得声明工具。");
            }
            for (String toolName : subAgent.tools()) {
                if (!parentTools.contains(toolName.trim())) {
                    throw new IllegalArgumentException(
                            "子智能体 " + subAgent.name() + " 声明的工具 " + toolName
                                    + " 不在父智能体的已知工具清单内 —— 子智能体的权限只能收紧不能放宽。"
                                    + "父智能体已知工具: " + parentTools);
                }
            }
        }
    }

    /**
     * 返回父智能体的已知工具清单。
     *
     * @param spec 智能体定义
     * @return 已知工具名集合；未声明工具时返回空集合
     */
    private static Set<String> parentKnownTools(AgentSpec spec) {
        Set<String> tools = new LinkedHashSet<>();
        for (ToolSpec tool : spec.tools()) {
            if (tool != null && tool.id() != null && !tool.id().isBlank()) {
                tools.add(tool.id().trim());
            }
        }
        // 权限能力声明的 knownTools 是「已知工具清单」的权威来源 ——
        // 它可能比 spec.tools() 更全（含 MCP 工具）。
        for (CapabilitySpec capability : spec.capabilities()) {
            if (capability == null
                    || !"permission".equals(capability.id())
                    || capability.config() == null) {
                continue;
            }
            Object knownTools = capability.config().get("knownTools");
            if (knownTools instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        tools.add(String.valueOf(item).trim());
                    }
                }
            }
        }
        return tools;
    }

    /**
     * 贡献子智能体清单片段 —— 告诉模型有哪些协作者可用、按什么方式派发。
     *
     * <p><b>只反映实际生效的结果</b>：片段内容来自本次装配真正登记的子智能体，
     * 不掺任何未登记的声明。
     *
     * <p><b>顺序与策略的关系</b>：
     * <ul>
     *   <li><b>顺序编排</b> —— 保留声明顺序。声明顺序就是派发次序，
     *       是定义的一部分，改动它等于改动定义；</li>
     *   <li><b>并行 / 层级编排</b> —— 按名称稳定排序。顺序在这两种策略下
     *       不承载语义，排序换来「同一组子智能体产出相同提示词」的可复现性。</li>
     * </ul>
     *
     * @param context   能力执行上下文
     * @param subAgents 子智能体声明清单
     * @param strategy  编排策略
     */
    private static void contributeSubAgentManifest(
            CapabilityContext context, List<SubAgentSpec> subAgents, String strategy) {
        List<SubAgentSpec> ordered = orderForManifest(subAgents, strategy);
        StringBuilder manifest = new StringBuilder();
        manifest.append("可用子智能体（").append(strategyDescription(strategy)).append("）：");
        for (SubAgentSpec subAgent : ordered) {
            manifest.append(System.lineSeparator())
                    .append("- ")
                    .append(subAgent.name())
                    .append("：")
                    .append(subAgent.description());
            if (subAgent.hasTools()) {
                manifest.append("（可用工具：").append(String.join("、", subAgent.tools())).append("）");
            }
            if (subAgent.isExposeToUser()) {
                manifest.append("（对用户可见）");
            }
        }
        context.contributePrompt(PromptPriority.SUBAGENT, manifest.toString());
    }

    /**
     * 按编排策略决定提示词中的子智能体排列顺序。
     *
     * @param subAgents 子智能体声明清单
     * @param strategy  编排策略
     * @return 排列后的清单
     */
    private static List<SubAgentSpec> orderForManifest(List<SubAgentSpec> subAgents, String strategy) {
        if (STRATEGY_SEQUENTIAL.equals(strategy)) {
            // 顺序编排：声明顺序即派发次序，予以保留。
            return subAgents;
        }
        // 并行 / 层级编排：顺序不承载语义 —— 按名称稳定排序换可复现性。
        List<SubAgentSpec> sorted = new ArrayList<>(subAgents);
        sorted.sort(Comparator.comparing(SubAgentSpec::name));
        return List.copyOf(sorted);
    }

    /**
     * 返回编排策略的可读说明。
     *
     * @param strategy 编排策略
     * @return 可读说明
     */
    private static String strategyDescription(String strategy) {
        return switch (strategy) {
            case STRATEGY_PARALLEL -> "并行编排：子任务互不依赖时同时派发";
            case STRATEGY_HIERARCHICAL -> "层级编排：子任务可继续向下拆分";
            default -> "顺序编排：后序子任务依赖前序结论，按次序派发";
        };
    }

    /**
     * 解析编排策略。
     *
     * <p><b>为什么大小写敏感</b>：{@code CapabilityConfigSchema} 把
     * {@code strategy} 声明为枚举键，{@code SpecValidator} 对枚举值做
     * <b>精确匹配</b>。若此处改成大小写不敏感，同一个键在两条入口上
     * 接受的取值集合就不一致 —— 规则漂移。schema 是契约，改 schema 影响面大，
     * 因此以 schema 为准。
     *
     * @param raw 原始取值；允许首尾空白
     * @return 规范化后的策略标识
     * @throws IllegalArgumentException 取值为空或不在合法集合内时抛出
     */
    private static String parseStrategy(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_STRATEGY
                            + " 取值不能为空，合法取值: " + STRATEGY_VALUES);
        }
        String normalized = raw.trim();
        if (!STRATEGY_VALUES.contains(normalized)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_STRATEGY + " 取值非法: " + raw
                            + "，合法取值: " + STRATEGY_VALUES);
        }
        return normalized;
    }
}
