package io.github.itaudio.agentplatform.spi.port;

import java.util.Map;
import java.util.Optional;

/**
 * 端口能力描述 —— 实现方<b>声明</b>自己具备哪些维度。
 *
 * <p><b>为什么是键值对而不是固定字段</b>：端口能力随层演进 ——
 * 检索端口要声明向量维度，记忆端口要声明作用域粒度，
 * 消息端口要声明投递语义。每新增一个维度就往契约里加一个字段，
 * 会让所有既有实现被迫改动签名；用键值对则<b>新增维度不改动契约签名</b>，
 * 既有实现零改动。
 *
 * <p><b>键名须为常量</b>：维度键名是跨模块的公共标识，
 * 因此以 {@code static final} 常量形式定义（本层已定义
 * {@link #VECTOR_DIMENSION}），禁止在调用方散落字面量。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现向量库客户端类型、数据库类型或任何框架类型。
 *
 * @param attributes 能力维度映射；缺省时视为空映射，不得为 {@code null}
 */
public record PortCapability(Map<String, String> attributes) {

    /**
     * 向量维度键名 —— 检索类端口声明其嵌入向量维度时使用。
     *
     * <p><b>装配期比对的基础</b>：装配期检查「所需维度」与
     * 「实现声明维度」是否一致，靠的就是这个键。
     */
    public static final String VECTOR_DIMENSION = "vectorDimension";

    /**
     * 降级标记键名 —— 实现声明自己是否为降级实现时使用。
     *
     * <p><b>为什么它是平台级的单一常量，而不是各端口各写一个</b>：
     * spec 要求「装配快照 SHALL 记录哪些端口使用了降级实现及降级原因」，
     * 而降级快照与降级指标都是<b>跨端口</b>的 ——
     * 若每个端口自带一个 {@code DEGRADED} 常量，
     * 各端口的键名就可能漂移（{@code degraded} / {@code isDegraded} / {@code fallback}），
     * 于是「这个实现是不是降级的」这件事<b>没有统一判据</b>：
     * 装配期与运行期各写一份判断，一处认、一处不认，
     * 降级事实就在快照里被漏记。
     *
     * <p>取值约定：{@code "true"} 表示降级实现，{@code "false"} 表示非降级实现。
     * 实现<b>必须</b>显式声明这个维度 ——
     * 未声明时平台无法区分「非降级」与「忘了声明」，
     * 而这两者的处置方式恰恰相反。
     */
    public static final String DEGRADED = "degraded";

    /**
     * 规范化构造：属性映射缺省时补齐为空映射，并冻结为不可变。
     *
     * <p><b>为什么冻结</b>：能力维度会被写进装配快照；
     * 若属性映射可变，运行期的一次误改就能让快照与实际装配结果不一致。
     *
     * <p><b>为什么先校验再冻结</b>：{@link Map#copyOf(Map)} 遇到空键或空值
     * 会抛 {@link NullPointerException}，那是一条难以定位的诊断 ——
     * 而能力维度正是装配期「所需维度 vs 实现声明维度」的比对依据，
     * 维度键名写错/null 掉必须以<b>可定位</b>的
     * {@link IllegalArgumentException} 暴露，不能退化成 NPE。
     *
     * @throws IllegalArgumentException 属性映射含空键、空值或空白键时抛出
     */
    public PortCapability {
        if (attributes != null) {
            for (Map.Entry<String, String> entry : attributes.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("能力维度键名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("能力维度取值不能为空: " + entry.getKey());
                }
            }
        }
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    /**
     * 构造一份带单个能力维度的端口能力。
     *
     * <p><b>为什么显式校验</b>：{@link Map#of(Object, Object)} 遇空键或空值抛
     * {@link NullPointerException}；维度键名写错是<b>配置错误</b>，
     * 应当以可定位的 {@link IllegalArgumentException} 暴露。
     *
     * @param key   维度键名；不可为空白
     * @param value 维度取值；不可为 {@code null}
     * @return 端口能力
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static PortCapability of(String key, String value) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("能力维度键名不能为空");
        }
        if (value == null) {
            throw new IllegalArgumentException("能力维度取值不能为空: " + key);
        }
        return new PortCapability(Map.of(key, value));
    }

    /**
     * 构造一份空能力的端口能力。
     *
     * @return 空能力
     */
    public static PortCapability of() {
        return new PortCapability(Map.of());
    }

    /**
     * 读取指定维度取值。
     *
     * @param key 维度键名
     * @return 维度取值；未声明该维度时返回空
     */
    public Optional<String> attribute(String key) {
        if (key == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(attributes.get(key));
    }

    /**
     * 判断本能力是否声明了指定维度。
     *
     * @param key 维度键名
     * @return 已声明返回 {@code true}
     */
    public boolean declares(String key) {
        return key != null && attributes.containsKey(key);
    }
}
