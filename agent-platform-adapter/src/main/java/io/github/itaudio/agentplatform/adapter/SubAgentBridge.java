package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration;
import io.agentscope.harness.agent.subagent.SubagentDeclaration;
import java.util.ArrayList;
import java.util.List;

/**
 * 子智能体桥接 —— 平台契约到框架声明的翻译层。
 *
 * <p><b>为什么单独成类</b>：框架的
 * {@code io.agentscope.harness.agent.subagent.SubagentDeclaration} 与平台的
 * {@link io.github.itaudio.agentplatform.spi.capability.SubAgentDeclaration}
 * 同名但语义不同。放在一个独立类里，让「两者的对应关系」集中在一处，
 * 便于逐项核对，也避免翻译逻辑混进 {@code HarnessAgentBuilder} 的主体。
 *
 * <p><b>框架类型不出 adapter 包</b>：本类是 <b>包级可见</b>的
 * （由 {@code AdapterBoundaryTest} 反射守护）——
 * 它的公开方法返回框架类型，因此不能是 {@code public}。
 * 框架声明的构造在 adapter 包内完成，下游拿到的仍是平台类型。
 *
 * <p><b>字段映射</b>：
 * <table border="1">
 *   <caption>平台契约 → 框架声明的字段对应</caption>
 *   <tr><th>平台</th><th>框架</th><th>说明</th></tr>
 *   <tr><td>{@code name}</td><td>{@code name}</td><td>子智能体标识</td></tr>
 *   <tr><td>{@code description}</td><td>{@code description}</td><td>职责描述</td></tr>
 *   <tr><td>{@code tools}</td><td>{@code tools}</td><td>可用工具清单</td></tr>
 *   <tr><td>{@code exposeToUser}</td><td>{@code exposeToUser}</td><td>是否对用户可见</td></tr>
 *   <tr><td>{@code maxIters}</td><td>{@code maxIters}</td><td>迭代上限</td></tr>
 *   <tr><td>{@code inheritParentPermissions}</td>
 *       <td>{@code inheritParentPermissions}</td><td>权限继承开关</td></tr>
 *   <tr><td>—</td><td>{@code mode = SUBAGENT}</td><td>声明即子智能体</td></tr>
 * </table>
 *
 * <p><b>平台未暴露的框架字段</b>：{@code workspaceMode} /
 * {@code workspacePath} / {@code inlineAgentsBody} / {@code model} /
 * {@code temperature} / {@code topP} / {@code variant} / {@code persistSession} /
 * {@code skills} 与全部远程相关字段 —— 它们属于框架接线细节或跨进程能力，
 * 平台契约刻意不暴露（见 design.md D2）。
 */
final class SubAgentBridge {

    private SubAgentBridge() {
    }

    /**
     * 把平台侧子智能体声明翻译成框架声明。
     *
     * @param platform 平台侧声明
     * @return 框架侧声明
     */
    static SubagentDeclaration translate(SubAgentDeclaration platform) {
        SubagentDeclaration.Builder builder = SubagentDeclaration.builder()
                .name(platform.name())
                .description(platform.description())
                // 声明即子智能体 —— 不是主智能体。
                .mode(io.agentscope.harness.agent.subagent.SubagentDeclaration.Mode.SUBAGENT)
                // 平台侧恒为继承父级权限（不提供「不继承」选项，
                // 因为「不继承」等价于「放宽」，与治理要求冲突）。
                .inheritParentPermissions(platform.inheritParentPermissions());
        if (platform.hasTools()) {
            builder.tools(new ArrayList<>(platform.tools()));
        }
        if (platform.exposeToUser()) {
            builder.exposeToUser(Boolean.TRUE);
        }
        if (platform.maxIters() != null) {
            builder.maxIters(platform.maxIters());
        }
        return builder.build();
    }

    /**
     * 把平台侧子智能体声明清单翻译成框架声明清单。
     *
     * @param platform 平台侧声明清单；可为 {@code null} 或空
     * @return 框架侧声明清单；输入为空时返回空清单
     */
    static List<SubagentDeclaration> translateAll(List<SubAgentDeclaration> platform) {
        if (platform == null || platform.isEmpty()) {
            return List.of();
        }
        List<SubagentDeclaration> translated = new ArrayList<>(platform.size());
        for (SubAgentDeclaration declaration : platform) {
            translated.add(translate(declaration));
        }
        return List.copyOf(translated);
    }
}
