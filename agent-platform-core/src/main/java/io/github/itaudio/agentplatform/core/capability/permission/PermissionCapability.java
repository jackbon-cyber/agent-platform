package io.github.itaudio.agentplatform.core.capability.permission;

import io.github.itaudio.agentplatform.core.capability.CapabilityConfigs;
import io.github.itaudio.agentplatform.core.capability.PlatformBuilders;
import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spi.capability.ConfigKeyAwareCapability;
import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.github.itaudio.agentplatform.spi.capability.PlatformAgentBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Map;

/**
 * 权限能力（{@code permission}）—— 工具调用的三级授权策略。
 *
 * <p><b>三级策略</b>：平台侧只认 {@link PermissionPolicy} 的
 * {@code ALLOW}（平台不额外设限）/ {@code REQUIRE_APPROVAL}（需人工审批）/
 * {@code DENY}（平台显式拒绝）；
 * 到框架 {@code PermissionBehavior} 的映射由 adapter 的
 * {@code PermissionFacade} 承担 —— core 不接触任何框架类型。
 *
 * <p><b>配置口径</b>：
 * <ul>
 *   <li>{@code defaultPolicy} —— 默认策略，取值 {@code ALLOW} /
 *       {@code DENY} / {@code REQUIRE_APPROVAL}，与
 *       {@code CapabilityConfigSchema} 声明的合法取值集合完全一致；</li>
 *   <li>{@code perTool} —— 逐工具策略（工具名 → 策略），
 *       其判定优先级高于默认策略；值域与默认策略完全一致；</li>
 *   <li>{@code knownTools} —— 已声明的工具名清单；
 *       逐工具策略引用了清单外的工具时，<b>装配期即拒绝</b>，
 *       不产生可运行实例（避免「为一个拼错的工具名静默放行」）。</li>
 * </ul>
 *
 * <p><b>提示词</b>：不贡献提示词片段 —— 权限是运行期约束，
 * 不是给模型看的上下文。
 */
public final class PermissionCapability implements AgentCapability, ConfigKeyAwareCapability {

    /** 能力标识 —— 契约全表内的一项。 */
    public static final String CAPABILITY_ID = "permission";

    /** 配置键：默认策略。 */
    public static final String CONFIG_DEFAULT_POLICY = "defaultPolicy";

    /** 配置键：逐工具策略。 */
    public static final String CONFIG_PER_TOOL = "perTool";

    /** 配置键：已知工具名清单。 */
    public static final String CONFIG_KNOWN_TOOLS = "knownTools";

    /**
     * 本能力生效的配置键集合 —— 与 schema 中 {@code permission} 的键一一对应。
     *
     * <p>由 {@link ConfigKeyAwareCapability} 的守护契约消费。
     *
     * <p><b>这里刻意没有 {@code timeoutSeconds}</b>：框架权限包
     * （{@code io.agentscope.core.permission.*}）没有超时概念，
     * spec 侧的权限要求也只有「始终允许 / 始终询问 / 拒绝」三态。
     * 该键已从 schema 中摘除 —— 见 {@code CapabilityConfigSchema} 的说明。
     */
    public static final Set<String> EFFECTIVE_CONFIG_KEYS =
            Set.of(CONFIG_DEFAULT_POLICY, CONFIG_PER_TOOL, CONFIG_KNOWN_TOOLS);

    /** 配置值：允许。 */
    private static final String POLICY_ALLOW = "ALLOW";

    /** 配置值：拒绝。 */
    private static final String POLICY_DENY = "DENY";

    /** 配置值：需人工审批。 */
    private static final String POLICY_REQUIRE_APPROVAL = "REQUIRE_APPROVAL";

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
        // 配置合法性在装配期全部检查完毕：非法配置不得产出可运行实例
        parsePolicy(
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_DEFAULT_POLICY, POLICY_DENY),
                CONFIG_DEFAULT_POLICY);
        Map<String, PermissionPolicy> perTool = parsePerTool(context);
        List<String> knownTools = parseKnownTools(context);

        if (!knownTools.isEmpty()) {
            for (String toolName : perTool.keySet()) {
                if (!knownTools.contains(toolName)) {
                    throw new IllegalArgumentException(
                            "能力 " + CAPABILITY_ID + " 的逐工具策略引用了未声明的工具: " + toolName
                                    + "，已声明工具: " + knownTools);
                }
            }
        }
    }

    @Override
    public void apply(CapabilityContext context, AgentBuilder builder) {
        PermissionPolicy defaultPolicy = parsePolicy(
                CapabilityConfigs.stringValue(context, CAPABILITY_ID, CONFIG_DEFAULT_POLICY, POLICY_DENY),
                CONFIG_DEFAULT_POLICY);
        Map<String, PermissionPolicy> perTool = parsePerTool(context);
        List<String> knownTools = parseKnownTools(context);

        PlatformAgentBuilder platformBuilder = PlatformBuilders.requirePlatformBuilder(builder);
        // 已知工具名清单一并传入：默认拒绝时为每个已知工具生成显式拒绝规则，
        // 使拒绝原因记录为「平台策略拒绝」而非「用户不可用」（R-T4-F2）。
        platformBuilder.permissionPolicy(defaultPolicy, perTool, knownTools);
    }

    /**
     * 解析逐工具策略。
     *
     * @param context 能力执行上下文
     * @return 工具名 → 平台侧策略；未配置时返回空映射
     */
    private static Map<String, PermissionPolicy> parsePerTool(CapabilityContext context) {
        Object raw = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_PER_TOOL);
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL + " 必须为「工具名 → 策略」的映射");
        }
        Map<String, PermissionPolicy> perTool = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            String toolName = entry.getKey() == null ? null : String.valueOf(entry.getKey()).trim();
            if (toolName == null || toolName.isEmpty()) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL + " 含空工具名");
            }
            Object policyValue = entry.getValue();
            if (policyValue == null) {
                throw new IllegalArgumentException(
                        "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_PER_TOOL
                                + " 中工具 " + toolName + " 的策略不能为空");
            }
            perTool.put(toolName, parsePolicy(String.valueOf(policyValue), toolName));
        }
        return Map.copyOf(perTool);
    }

    /**
     * 解析已知工具名清单。
     *
     * @param context 能力执行上下文
     * @return 工具名列表；未配置时返回空列表
     */
    private static List<String> parseKnownTools(CapabilityContext context) {
        Object raw = CapabilityConfigs.of(context, CAPABILITY_ID).get(CONFIG_KNOWN_TOOLS);
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> rawList)) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的配置 " + CONFIG_KNOWN_TOOLS + " 必须为工具名列表");
        }
        return rawList.stream()
                .filter(java.util.Objects::nonNull)
                .map(String::valueOf)
                .map(String::trim)
                .filter(name -> !name.isEmpty())
                .toList();
    }

    /**
     * 把配置中的策略取值解析为平台侧策略。
     *
     * @param raw    原始取值
     * @param source 出处（用于错误信息）
     * @return 平台侧策略
     * @throws IllegalArgumentException 取值非法时抛出
     */
    private static PermissionPolicy parsePolicy(String raw, String source) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的策略取值不能为空（来源: " + source + "）");
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case POLICY_ALLOW -> PermissionPolicy.ALLOW;
            case POLICY_DENY -> PermissionPolicy.DENY;
            case POLICY_REQUIRE_APPROVAL -> PermissionPolicy.REQUIRE_APPROVAL;
            default -> throw new IllegalArgumentException(
                    "能力 " + CAPABILITY_ID + " 的策略取值非法: " + raw + "（来源: " + source
                            + "），合法取值: " + POLICY_ALLOW + " / " + POLICY_DENY
                            + " / " + POLICY_REQUIRE_APPROVAL);
        };
    }
}
