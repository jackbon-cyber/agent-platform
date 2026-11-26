package io.github.itaudio.agentplatform.core.assembly;

import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.util.List;
import java.util.Map;

/**
 * 代码式补充 —— 由代码补上的、平台格式无法直接表达的部分。
 *
 * <p><b>为什么用 record 承载</b>：代码式补充的内容必须能一次性交给装配器，
 * 否则「声明式 + 代码式」的合并就散落在多处调用点上，
 * 容易出现「有的入口合并了、有的入口没合并」的旁路。
 * 一个 record 让补充内容<b>成为一个整体</b>，装配器只有一条入口。
 *
 * <p><b>补充的是什么</b>：能力声明（{@link CapabilitySpec}）与工具声明
 * （{@link ToolSpec}）—— 二者都是平台格式里已有的结构，
 * 因此补充进来的内容与声明式内容<b>同构</b>，
 * 合并后交给注册表的仍是一份普通的 {@code AgentSpec}。
 *
 * @param capabilities 代码式补充的能力声明
 * @param tools        代码式补充的工具声明
 */
public record CodeSpecSupplement(
        List<CapabilitySpec> capabilities,
        List<ToolSpec> tools) {

    /**
     * 缺省构造：不补充任何内容。
     */
    public CodeSpecSupplement() {
        this(List.of(), List.of());
    }

    /**
     * 只补充能力声明。
     *
     * @param capabilities 能力声明
     * @return 补充内容
     */
    public static CodeSpecSupplement ofCapabilities(List<CapabilitySpec> capabilities) {
        return new CodeSpecSupplement(capabilities, List.of());
    }

    /**
     * 只补充工具声明。
     *
     * @param tools 工具声明
     * @return 补充内容
     */
    public static CodeSpecSupplement ofTools(List<ToolSpec> tools) {
        return new CodeSpecSupplement(List.of(), tools);
    }

    /**
     * 规范化构造：列表缺省时视为空列表。
     *
     * @param capabilities 代码式补充的能力声明
     * @param tools        代码式补充的工具声明
     */
    public CodeSpecSupplement {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    /**
     * 判断补充内容是否为空。
     *
     * @return 是否为空
     */
    public boolean isEmpty() {
        return capabilities.isEmpty() && tools.isEmpty();
    }

    /**
     * 把补充内容转换为普通的能力声明清单。
     *
     * @return 能力声明清单
     */
    public List<CapabilitySpec> capabilityList() {
        return capabilities;
    }

    /**
     * 把补充内容转换为普通的工具声明清单。
     *
     * @return 工具声明清单
     */
    public List<ToolSpec> toolList() {
        return tools;
    }

    /**
     * 保留 {@link Map} 的可达性 —— 补充内容本身不含映射，
     * 转换器需要时自行构造。
     *
     * @return 永远返回 {@code null}；本方法仅为 javadoc 交叉引用而存在
     */
    static Class<?> mapType() {
        return Map.class;
    }
}
