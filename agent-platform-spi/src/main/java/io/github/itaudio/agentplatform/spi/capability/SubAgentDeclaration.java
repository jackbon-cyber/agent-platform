package io.github.itaudio.agentplatform.spi.capability;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 子智能体声明 —— 契约层的纯平台类型，零技术栈依赖。
 *
 * <p><b>为什么是平台类型而不是框架类型</b>：框架的
 * {@code io.agentscope.harness.agent.subagent.SubagentDeclaration} 暴露了大量
 * 框架接线细节（工作区模式与路径、内联提示词体、温度、topP、变体、
 * 持久会话、远程子智能体的 URL 与请求头……）。若直接把它放进契约层，
 * 契约就退化成框架的镜像 —— 框架一改，契约就破。
 *
 * <p>因此本类型只表达<b>业务语义</b>：
 * <ul>
 *   <li>{@link #name()} —— 子智能体标识；</li>
 *   <li>{@link #description()} —— 职责描述，模型据此判断何时调用；</li>
 *   <li>{@link #ref()} —— 引用的定义版本（{@code 名称+版本}）；</li>
 *   <li>{@link #capabilities()} —— 该子智能体额外启用的能力标识；</li>
 *   <li>{@link #tools()} —— 该子智能体可用的工具清单（<b>权限收紧的作用域</b>）；</li>
 *   <li>{@link #exposeToUser()} —— 是否对用户可见；</li>
 *   <li>{@link #maxIters()} —— 迭代上限；</li>
 *   <li>{@link #inheritParentPermissions()} —— 是否继承父级权限。</li>
 * </ul>
 * 框架接线由 adapter 翻译完成（见 adapter 层的子智能体桥接）。
 *
 * <p><b>权限收紧的语义</b>：{@link #tools()} 声明的是该子智能体
 * <b>额外可用</b>的工具集合，它必须是父智能体已知工具的<b>子集</b> ——
 * 平台在装配期强制这条约束，放宽请求被拒绝。
 *
 * <p><b>不提供「不继承父级权限」的选项</b>：语义上「不继承」等价于
 * 「放宽」，与「子智能体不得获得父智能体没有的工具权限」的治理要求冲突。
 * {@link #inheritParentPermissions()} 因此恒为 {@code true}，
 * 保留该字段只是为了在错误消息与审计中表达这一事实。
 *
 * <p><b>相等性</b>：基于<b>全部字段</b> —— record 的默认实现即符合语义。
 * 之所以不显式重写 {@code equals} / {@code hashCode}，是因为重写版在
 * record 增删字段时<b>不会自动跟随</b>，会静默产生「新增字段不参与相等性」
 * 的缺陷；意图记录在类型层面即足够。
 */
public record SubAgentDeclaration(
        String name,
        String description,
        String ref,
        List<String> capabilities,
        List<String> tools,
        boolean exposeToUser,
        Integer maxIters,
        boolean inheritParentPermissions) {

    /**
     * 规范化构造 —— 缺省值与合法性校验在此一次性完成。
     *
     * <p><b>为什么校验放在构造期</b>：子智能体声明由能力在装配期翻译并
     * 交给 adapter。若非法值能构造出来，错误会漂移到更靠后的环节
     * （甚至到运行期），错误消息也失去上下文。构造期拒绝是最早的失败点。
     *
     * @throws IllegalArgumentException 名称或职责描述为空白、引用为空白、
     *         迭代上限非正时抛出；异常消息指明具体字段
     */
    public SubAgentDeclaration {
        name = requireText(name, "子智能体名称");
        description = requireText(description, "子智能体职责描述");
        ref = requireText(ref, "子智能体引用的定义版本");
        capabilities = copyDistinct(capabilities, "能力标识");
        tools = copyDistinct(tools, "工具名");
        if (maxIters != null && maxIters <= 0) {
            throw new IllegalArgumentException(
                    "子智能体 " + name + " 的迭代上限必须为正数: " + maxIters);
        }
    }

    /**
     * 构造一个「不额外启用能力、不额外声明工具、不可见、继承父级权限」的子智能体声明。
     *
     * @param name        子智能体标识
     * @param description 职责描述
     * @param ref        引用的定义版本
     * @return 子智能体声明
     */
    public static SubAgentDeclaration of(String name, String description, String ref) {
        return new SubAgentDeclaration(
                name, description, ref, List.of(), List.of(), false, null, true);
    }

    /**
     * 校验并返回非空文本。
     *
     * @param value     原始值
     * @param fieldName 字段名（用于错误消息）
     * @return 去首尾空白后的文本
     * @throws IllegalArgumentException 值为 {@code null} 或空白时抛出
     */
    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + "不能为空");
        }
        return value.trim();
    }

    /**
     * 复制并去重清单 —— 保持声明顺序，且拒绝空白项。
     *
     * <p><b>为什么不用 {@code List.copyOf}</b>：{@code List.copyOf}
     * <b>不承诺保留迭代顺序</b>（JDK 规范如此）。子智能体的工具清单顺序在
     * 顺序编排下承载语义（派发次序），不能被悄悄打乱。
     *
     * @param values    原始清单；可为 {@code null}（视为空）
     * @param fieldName 元素名（用于错误消息）
     * @return 不可变清单
     * @throws IllegalArgumentException 含 {@code null} 或空白元素时抛出
     */
    private static List<String> copyDistinct(List<String> values, String fieldName) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(fieldName + "不能为空白");
            }
            distinct.add(value.trim());
        }
        return Collections.unmodifiableList(new ArrayList<>(distinct));
    }

    /**
     * 返回该声明是否声明了额外的工具。
     *
     * @return 有工具清单时为 {@code true}
     */
    public boolean hasTools() {
        return !tools.isEmpty();
    }

    /**
     * 返回该声明的工具名不可变集合。
     *
     * @return 工具名集合
     */
    public Set<String> toolNames() {
        return new LinkedHashSet<>(tools);
    }

    /**
     * 返回该声明的能力标识不可变集合。
     *
     * @return 能力标识集合
     */
    public Set<String> capabilityIds() {
        return new LinkedHashSet<>(capabilities);
    }
}
