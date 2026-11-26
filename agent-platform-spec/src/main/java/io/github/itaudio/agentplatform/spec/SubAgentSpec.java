package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.List;

/**
 * 子智能体声明。
 *
 * <p>通过「名称 + 版本」引用另一个智能体定义（而非嵌入对象），
 * 以避免 {@link AgentSpec} 出现自引用结构。
 *
 * <p><b>字段分两组</b>：
 * <ul>
 *   <li><b>身份组</b> —— {@code name} / {@code description} / {@code ref} /
 *       {@code capabilities}：这个子智能体是谁、引用哪个定义、额外启用哪些能力；</li>
 *   <li><b>权限组</b> —— {@code tools} / {@code exposeToUser} / {@code maxIters}：
 *       它能用哪些工具、是否对用户可见、迭代上限是多少。</li>
 * </ul>
 *
 * <p><b>权限组的语义</b>：{@code tools} 声明的是该子智能体
 * <b>额外可用</b>的工具集合，它必须是父智能体已知工具的<b>子集</b> ——
 * 平台在装配期强制这条约束（见 {@code MultiAgentCapability}），
 * 放宽请求被拒绝并给出可定位消息。
 *
 * <p><b>向后兼容</b>：权限组字段全部可选，缺省取安全值
 * （无额外工具、不可见、迭代上限交由框架决定），
 * 既有只写身份组的定义行为完全不变。
 *
 * @param name        子智能体标识
 * @param description 职责描述 —— 模型据此判断何时调用该子智能体
 * @param ref         引用的定义版本（格式为 {@code 名称+版本}）
 * @param capabilities 该子智能体额外启用的能力标识清单
 * @param tools       该子智能体额外可用的工具名清单（父级已知工具的子集）
 * @param exposeToUser 是否对用户可见；缺省为不可见
 * @param maxIters    迭代上限；缺省为 {@code null}（由框架决定）
 */
public record SubAgentSpec(
        String name,
        String description,
        String ref,
        List<String> capabilities,
        List<String> tools,
        Boolean exposeToUser,
        Integer maxIters) {

    /**
     * 规范化构造：{@code capabilities} 与 {@code tools} 缺省视为空列表，
     * {@code exposeToUser} 缺省视为不可见，{@code maxIters} 缺省为 {@code null}。
     */
    @JsonCreator
    public SubAgentSpec {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        tools = tools == null ? List.of() : List.copyOf(tools);
        exposeToUser = exposeToUser == null ? Boolean.FALSE : exposeToUser;
    }

    /**
     * 兼容只含身份组字段的构造 —— 无额外工具、不可见、迭代上限交由框架决定。
     *
     * @param name        子智能体标识
     * @param description 职责描述
     * @param ref         引用的定义版本
     * @param capabilities 额外启用的能力标识清单
     */
    public SubAgentSpec(String name, String description, String ref, List<String> capabilities) {
        this(name, description, ref, capabilities, List.of(), Boolean.FALSE, null);
    }

    /**
     * 规范化：{@code capabilities} 为 null 时视为空列表（无额外启用的能力）。
     *
     * @return 字段齐备的子智能体声明
     */
    public SubAgentSpec normalized() {
        return new SubAgentSpec(
                name, description, ref, capabilities, tools, exposeToUser, maxIters);
    }

    /**
     * 返回该声明是否声明了额外工具。
     *
     * @return 有工具清单时为 {@code true}
     */
    public boolean hasTools() {
        return !tools.isEmpty();
    }

    /**
     * 返回该声明是否对用户可见。
     *
     * @return 可见时为 {@code true}
     */
    public boolean isExposeToUser() {
        return Boolean.TRUE.equals(exposeToUser);
    }
}
