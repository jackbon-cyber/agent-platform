package io.github.itaudio.agentplatform.spi.mcp;

import io.github.itaudio.agentplatform.spi.capability.PermissionPolicy;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MCP 工具的权限策略映射 —— 工具调用名 → 平台侧权限策略。
 *
 * <p><b>为什么复用 {@link PermissionPolicy} 而不是另造一套词汇</b>（R-T4-F4 的同类教训）：
 * spec 要求 MCP 工具的权限策略是「始终允许 / 始终询问 / 拒绝」，
 * 与 {@code permission} 能力的逐工具策略<b>是同一套三级语义</b>。
 * 若 MCP 侧另造一套（例如 {@code ALWAYS/ASK/NEVER}），
 * 用户在同一个定义里写两种词汇，平台侧还得做一次翻译 ——
 * 而翻译层正是「配置写了却不生效」这类缺陷的高发地。
 *
 * <p><b>逐工具策略与默认策略的关系</b>：与 {@code permission} 能力一致 ——
 * 逐工具策略<b>优先于</b>默认策略；未出现在逐工具策略中的工具适用默认策略。
 *
 * <p><b>零技术栈</b>：只用 JDK 类型与 {@link PermissionPolicy}（平台契约类型）。
 *
 * @param defaultPolicy 默认权限策略
 * @param perTool       逐工具策略（工具调用名 → 策略）
 */
public record McpToolPolicy(
        PermissionPolicy defaultPolicy,
        Map<String, PermissionPolicy> perTool) {

    /**
     * 规范化构造：映射冻结并复制。
     *
     * @throws IllegalArgumentException 默认策略为 {@code null} 时抛出
     */
    public McpToolPolicy {
        if (defaultPolicy == null) {
            throw new IllegalArgumentException("MCP 工具的默认权限策略不能为空");
        }
        perTool = perTool == null ? Map.of() : Map.copyOf(perTool);
    }

    /**
     * 返回指定工具的<b>生效</b>权限策略。
     *
     * @param qualifiedName 工具的调用名；不可为 {@code null}
     * @return 生效的权限策略
     */
    public PermissionPolicy policyFor(String qualifiedName) {
        PermissionPolicy explicit = perTool.get(qualifiedName);
        return explicit == null ? defaultPolicy : explicit;
    }

    /**
     * 返回全部逐工具策略条目，按声明顺序。
     *
     * @return 工具调用名 → 策略
     */
    public Map<String, PermissionPolicy> perToolPolicies() {
        return new LinkedHashMap<>(perTool);
    }
}
