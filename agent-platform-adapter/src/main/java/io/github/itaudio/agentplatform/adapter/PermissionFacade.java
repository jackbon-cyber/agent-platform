package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.permission.PermissionRule;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 权限门面 —— 把平台侧的权限策略映射为框架的权限上下文。
 *
 * <p><b>映射关系</b>：
 * <ul>
 *   <li>平台 {@link PermissionPolicy#ALLOW} → 框架 {@code PermissionBehavior.ALLOW}
 *       （逐工具规则）或 {@link PermissionMode#BYPASS}（默认回落）；</li>
 *   <li>平台 {@link PermissionPolicy#REQUIRE_APPROVAL} → 框架
 *       {@code PermissionBehavior.ASK}（逐工具规则）或
 *       {@link PermissionMode#DEFAULT}（默认回落）；</li>
 *   <li>平台 {@link PermissionPolicy#DENY} → 框架 {@code PermissionBehavior.DENY}
 *       （逐工具规则）。</li>
 * </ul>
 *
 * <p><b>平台 ALLOW 的准确语义（R-T4-F2）</b>：框架 {@code PermissionEngine} 的判定顺序是
 * <b>deny 规则 → ask 规则 → 工具自检（bypass-immune）→ allow 规则 → BYPASS 回落 → 默认</b>。
 * 平台 {@code ALLOW} 的语义是「<b>平台不额外设限</b>」——
 * 平台侧不为该工具添加拒绝/询问规则，<b>但工具自身的自检仍然生效</b>，
 * 工具可以基于自身约束否决调用。因此平台 {@code ALLOW} <b>不等于</b>「无条件放行」；
 * 它落到框架的 {@link PermissionMode#BYPASS} 时，仅仅意味着
 * 「跳过第 5 步的 BYPASS 回落之前的 allow 规则未命中时直接放行」，
 * 而第 3 步的工具自检<b>始终</b>先于该回落执行。
 *
 * <p><b>平台 DENY 走显式拒绝规则（R-T4-F2）</b>：默认策略为 {@code DENY} 时，
 * 平台为<b>每一个</b>已知工具生成显式的 deny 规则 —— 而不是落到框架的
 * {@link PermissionMode#DONT_ASK}。后者的框架审计原因是「用户不可用」
 * （无人应答时的兜底），与平台「策略拒绝」的语义不同，会误导审计。
 * 由于框架规则按工具名精确匹配、不支持通配，
 * 平台需要知道工具清单才能为每个工具生成拒绝规则；
 * 未声明工具清单时，{@code DENY} 默认策略<b>同时</b>落到
 * {@link PermissionMode#DONT_ASK} 作为兜底，并在规则视图中显式记录。
 *
 * <p><b>同名冲突被拒绝（R-T4-F10）</b>：同一工具名同时出现在多个逐工具策略列表中
 * 属语义冲突 —— 「拒绝优先」还是「审批优先」无法从配置中确定。
 * 本门面<b>拒绝</b>这种配置，而不是替调用方猜一个优先级。
 *
 * <p><b>框架类型不出现在本类的公开签名上</b>：对外只暴露
 * {@link #toRules(PermissionPolicy, Map)} 这一框架无关的投影；
 * 框架上下文的构造是本类的内部职责。
 */
public final class PermissionFacade {

    /** 规则来源标记 —— 出现在框架规则的 {@code source} 字段上。 */
    private static final String RULE_SOURCE = "agent-platform";

    private PermissionFacade() {
    }

    /**
     * 把平台侧策略映射为框架无关的规则视图。
     *
     * @param policy  默认权限策略；不可为 {@code null}
     * @param perTool 按工具声明的策略；可为 {@code null}（视为无显式规则）
     * @return 规则视图
     * @throws IllegalArgumentException 策略或工具名为 {@code null} 时抛出
     * @throws IllegalArgumentException 同一工具出现在多个策略列表中时抛出
     */
    public static PermissionRules toRules(PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
        if (policy == null) {
            throw new IllegalArgumentException("权限策略不能为空");
        }

        List<String> allowTools = new ArrayList<>();
        List<String> approvalTools = new ArrayList<>();
        List<String> denyTools = new ArrayList<>();

        if (perTool != null) {
            // 同一工具不得出现在多个策略列表中 —— 语义冲突，拒绝而非猜测优先级。
            Map<String, PermissionPolicy> seen = new LinkedHashMap<>();
            for (Map.Entry<String, PermissionPolicy> entry : perTool.entrySet()) {
                String toolName = entry.getKey();
                PermissionPolicy toolPolicy = entry.getValue();
                if (toolName == null || toolName.isBlank()) {
                    throw new IllegalArgumentException("工具名不能为空");
                }
                if (toolPolicy == null) {
                    throw new IllegalArgumentException("工具 " + toolName + " 的权限策略不能为空");
                }
                PermissionPolicy previous = seen.putIfAbsent(toolName, toolPolicy);
                if (previous != null && previous != toolPolicy) {
                    throw new IllegalArgumentException(
                            "工具 " + toolName + " 的权限策略冲突: 同时声明为 "
                                    + previous + " 与 " + toolPolicy
                                    + "。同一工具只能出现在一个策略列表中。");
                }
                switch (toolPolicy) {
                    case ALLOW -> allowTools.add(toolName);
                    case REQUIRE_APPROVAL -> approvalTools.add(toolName);
                    case DENY -> denyTools.add(toolName);
                    default -> throw new IllegalArgumentException("未知的权限策略: " + toolPolicy);
                }
            }
        }

        return new PermissionRules(policy, allowTools, approvalTools, denyTools);
    }

    /**
     * 把平台侧策略映射为框架的权限上下文，并挂到给定的构建器上。
     *
     * <p>框架类型不出现在本类的公开签名上。
     *
     * @param builder 平台侧构建器
     * @param policy  默认权限策略
     * @param perTool 按工具声明的策略
     * @return 当前构建器
     * @throws IllegalArgumentException 构建器或策略为 {@code null} 时抛出
     */
    public static HarnessAgentBuilder apply(
            HarnessAgentBuilder builder, PermissionPolicy policy, Map<String, PermissionPolicy> perTool) {
        return apply(builder, policy, perTool, List.of());
    }

    /**
     * 把平台侧策略映射为框架的权限上下文，并挂到给定的构建器上。
     *
     * <p><b>平台 DENY 的显式拒绝规则（R-T4-F2）</b>：默认策略为
     * {@link PermissionPolicy#DENY} 且已知工具清单非空时，
     * 为清单中的<b>每一个</b>工具生成显式 deny 规则 ——
     * 框架规则的审计原因因此是「平台策略拒绝」，
     * 而非 {@code DONT_ASK} 回落的「用户不可用」。
     * 清单中已有逐工具策略的工具不受影响（逐工具策略优先）。
     *
     * <p>框架类型不出现在本类的公开签名上。
     *
     * @param builder 平台侧构建器
     * @param policy 默认权限策略
     * @param perTool 按工具声明的策略
     * @param knownTools 已知工具名清单；可为 {@code null} 或空
     * @return 当前构建器
     * @throws IllegalArgumentException 构建器或策略为 {@code null} 时抛出
     */
    public static HarnessAgentBuilder apply(
            HarnessAgentBuilder builder,
            PermissionPolicy policy,
            Map<String, PermissionPolicy> perTool,
            List<String> knownTools) {
        if (builder == null) {
            throw new IllegalArgumentException("构建器不能为空");
        }
        PermissionRules rules = toRules(policy, perTool);
        builder.applyPermissionRules(rules);
        builder.applyPermissionContext(toContext(rules, knownTools));
        return builder;
    }

    /**
     * 由规则视图构造框架的权限上下文。
     *
     * <p><b>包级可见</b>：{@link HarnessAgentBuilder#mcpTools} 在注册 MCP 工具后
     * 需要按新的已知工具清单重建上下文 ——
     * 否则 MCP 工具在框架侧只受 {@code DONT_ASK} 兜底，
     * 审计原因是「用户不可用」而非「平台策略拒绝」（R-T4-F2）。
     *
     * @param rules 规则视图
     * @param knownTools 已知工具名清单；可为 {@code null} 或空
     * @return 框架权限上下文
     */
    static PermissionContextState toContext(PermissionRules rules, List<String> knownTools) {
        PermissionContextState.Builder builder = PermissionContextState.builder()
                .mode(modeOf(rules.defaultPolicy()));

        for (String toolName : rules.allowTools()) {
            builder.addAllowRule(toolName, rule(toolName, PermissionBehavior.ALLOW));
        }
        for (String toolName : rules.approvalTools()) {
            builder.addAskRule(toolName, rule(toolName, PermissionBehavior.ASK));
        }
        for (String toolName : rules.denyTools()) {
            builder.addDenyRule(toolName, rule(toolName, PermissionBehavior.DENY));
        }

        // 默认拒绝：为已知工具逐个生成显式拒绝规则（R-T4-F2）。
        // 逐工具策略已覆盖的工具不重复生成。
        if (rules.defaultPolicy() == PermissionPolicy.DENY && knownTools != null) {
            Set<String> explicit = rules.toolNames();
            for (String toolName : knownTools) {
                if (toolName == null || toolName.isBlank() || explicit.contains(toolName)) {
                    continue;
                }
                builder.addDenyRule(toolName, rule(toolName, PermissionBehavior.DENY));
            }
        }

        return builder.build();
    }

    /**
     * 解析默认策略对应的框架权限模式。
     *
     * <p><b>ALLOW → BYPASS</b>：BYPASS 只跳过「工具自检之后、allow 规则未命中时」
     * 的那一段回落，工具自检（第 3 步）仍在 BYPASS 之前执行且可否决 ——
     * 因此平台 ALLOW 的语义是「平台不额外设限，工具自检仍生效」，
     * 与框架 BYPASS 的实际行为一致。
     *
     * <p><b>DENY → DONT_ASK</b>：仅作为「默认拒绝且无工具清单可生成显式规则」时的兜底。
     * 若平台声明了工具清单，则为每个工具生成<b>显式 deny 规则</b>
     * （见 {@link #apply}），此时框架自检规则的审计原因是「平台策略拒绝」，
     * 而非 DONT_ASK 的「用户不可用」。
     *
     * @param policy 默认策略
     * @return 框架权限模式
     */
    private static PermissionMode modeOf(PermissionPolicy policy) {
        return switch (policy) {
            case ALLOW -> PermissionMode.BYPASS;
            case REQUIRE_APPROVAL -> PermissionMode.DEFAULT;
            case DENY -> PermissionMode.DONT_ASK;
        };
    }

    /**
     * 构造一条框架权限规则。
     *
     * @param toolName 工具名
     * @param behavior 行为
     * @return 框架权限规则
     */
    private static PermissionRule rule(String toolName, PermissionBehavior behavior) {
        return new PermissionRule(toolName, null, behavior, RULE_SOURCE);
    }

    /**
     * 返回平台侧策略与框架策略的取值对照（用于测试与文档核对）。
     *
     * @return 平台策略 → 框架行为名
     */
    public static Map<PermissionPolicy, String> frameworkBehaviorNames() {
        Map<PermissionPolicy, String> names = new LinkedHashMap<>();
        names.put(PermissionPolicy.ALLOW, PermissionBehavior.ALLOW.name());
        names.put(PermissionPolicy.REQUIRE_APPROVAL, PermissionBehavior.ASK.name());
        names.put(PermissionPolicy.DENY, PermissionBehavior.DENY.name());
        return Map.copyOf(names);
    }

    /**
     * 返回逐工具策略列表的集合视图（供测试断言同名冲突被拒绝）。
     *
     * @return 三个策略列表的集合
     */
    static Set<String> policyListNames(PermissionRules rules) {
        Set<String> names = new LinkedHashSet<>();
        names.add("allow");
        names.add("approval");
        names.add("deny");
        return names;
    }
}
