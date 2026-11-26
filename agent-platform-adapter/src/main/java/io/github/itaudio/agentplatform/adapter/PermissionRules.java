package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 平台侧的权限规则视图 —— 框架无关的只读投影。
 *
 * <p>它是 {@link PermissionFacade} 映射结果的<b>框架无关</b>形态：
 * adapter 的公开签名上不得出现 {@code io.agentscope.*} 类型
 * （由 {@code AdapterBoundaryTest} 守护），因此需要对外观察映射结果时，
 * 只能观察这份只含字符串的规则投影。
 *
 * <p><b>默认策略与逐工具策略分开表达</b>：框架的 {@code PermissionEngine}
 * 按工具名精确匹配规则、不支持通配，因此「适用于所有工具」的默认策略
 * 落到框架的权限模式上，而逐工具策略才是真正的规则条目。
 * 本视图用 {@link #defaultPolicy()} 单独承载默认策略，
 * 三个工具列表只承载逐工具条目 —— 避免出现「默认拒绝」与「某工具放行」
 * 并列时看似矛盾的读数。
 *
 * @param defaultPolicy 默认权限策略
 * @param allowTools    被显式放行的工具名
 * @param approvalTools 需显式人工审批的工具名
 * @param denyTools     被显式拒绝的工具名
 */
public record PermissionRules(
        PermissionPolicy defaultPolicy,
        List<String> allowTools,
        List<String> approvalTools,
        List<String> denyTools) {

    /**
     * 规范化构造：列表缺省视为空列表，并统一复制为不可变列表。
     *
     * <p><b>同名冲突被拒绝（R-T4-F10）</b>：同一工具名同时出现在多个策略列表中
     * 属语义冲突 ——「拒绝优先」还是「审批优先」无法从配置中确定。
     * 本构造器<b>拒绝</b>这种状态，而不是替调用方猜一个优先级。
     *
     * @throws IllegalArgumentException 同一工具出现在多个策略列表中时抛出
     */
    public PermissionRules {
        allowTools = allowTools == null ? List.of() : List.copyOf(allowTools);
        approvalTools = approvalTools == null ? List.of() : List.copyOf(approvalTools);
        denyTools = denyTools == null ? List.of() : List.copyOf(denyTools);

        java.util.Map<String, String> owners = new java.util.LinkedHashMap<>();
        for (String tool : allowTools) {
            owners.put(tool, "allow");
        }
        for (String tool : approvalTools) {
            String previous = owners.putIfAbsent(tool, "approval");
            if (previous != null) {
                throw new IllegalArgumentException(
                        "工具 " + tool + " 的权限策略冲突: 同时声明为 " + previous + " 与 approval");
            }
        }
        for (String tool : denyTools) {
            String previous = owners.putIfAbsent(tool, "deny");
            if (previous != null) {
                throw new IllegalArgumentException(
                        "工具 " + tool + " 的权限策略冲突: 同时声明为 " + previous + " 与 deny");
            }
        }
    }

    /**
     * 返回逐工具策略中出现过的全部工具名。
     *
     * @return 工具名集合
     */
    public Set<String> toolNames() {
        Set<String> names = new LinkedHashSet<>();
        names.addAll(allowTools);
        names.addAll(approvalTools);
        names.addAll(denyTools);
        return Set.copyOf(names);
    }
}
