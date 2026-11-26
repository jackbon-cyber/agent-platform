package io.github.itaudio.agentplatform.spec.port;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 端口选择声明 —— 智能体定义侧对某个端口<b>点名</b>使用哪个实现。
 *
 * <p><b>它落在 spec 模块的原因</b>：选择声明是「智能体定义」的一部分，
 * 会被 {@code IntegrationSpec} 一类的定义对象引用；
 * 而 spec 模块不能反向依赖 spi 模块（否则形成循环依赖），
 * 因此凡是需要出现在定义里的类型都放在 spec 一侧。
 *
 * <p><b>它只表达「意图」，不表达「实现」</b>：定义里写的是
 * 「消息总线用哪一个实现」，而不是「消息总线怎么收发」——
 * 实现细节留在 adapter 的实现类里，换实现无需改定义。
 *
 * <p><b>可被 Jackson 往返</b>：本 record 出现在智能体定义的 JSON/YAML 表示里，
 * 因此字段名 {@code portId} / {@code implementationId} / {@code options}
 * 是公开的数据契约。
 *
 * @param portId         端口标识；不可为空白
 * @param implementationId 被点名使用的实现标识；不可为空白
 * @param options        该次选择的差异化选项；缺省时视为空映射
 */
public record PortSelection(
        String portId,
        String implementationId,
        Map<String, Object> options) {

    /**
     * 能力要求选项键名 —— 定义侧声明「所选实现必须具备哪些能力维度」。
     *
     * <p><b>取值形态</b>：一个映射，键为能力维度名（与实现声明的
     * {@code PortCapability} 属性名同构，如 {@code vectorDimension}），
     * 值为该维度必须达到的取值。示例：
     * <pre>{@code
     * options:
     *   requiredCapability:
     *     vectorDimension: "1024"
     * }</pre>
     *
     * <p><b>为什么用保留键而不是把能力维度平铺进 options</b>：
     * {@code options} 是<b>实现方的差异化配置</b>（队列名、重试次数之类），
     * 各实现自定义。若把「平台侧的能力要求」也平铺进去，
     * 两类语义会混在同一张表里 —— 装配期分不清哪个键该拿来校验能力。
     * 独立保留键让「要求」与「配置」在结构上分开。
     *
     * <p><b>为什么放在 spec 而不是 spi</b>：本 record 整体落在 spec
     * （{@code IntegrationSpec} 引用它），此处保持同一模块，避免跨模块耦合。
     */
    public static final String REQUIRED_CAPABILITY = "requiredCapability";

    /**
     * 规范化构造：校验必填字段，并把选项映射冻结为不可变。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    @JsonCreator
    public PortSelection {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("端口实现标识不能为空");
        }
        portId = portId.trim();
        implementationId = implementationId.trim();
        options = options == null ? Map.of() : Map.copyOf(options);
    }

    /**
     * 读取定义侧声明的能力要求。
     *
     * <p><b>未声明时返回空映射</b>：没有要求就没有校验 ——
     * 定义侧没写清楚向量维度，不该由平台替它猜一个。
     *
     * <p><b>取值一律按字符串比对</b>：YAML 里写 {@code 1024} 是整数、
     * 写 {@code "1024"} 是字符串，而实现侧声明的能力维度也是字符串。
     * 统一转成字符串再比，避免「1024 与 "1024" 不相等」这种纯写法差异
     * 造成误判。
     *
     * @return 能力维度名 → 要求取值；未声明时返回空映射
     */
    public Map<String, String> requiredCapability() {
        Object declared = options.get(REQUIRED_CAPABILITY);
        if (!(declared instanceof Map<?, ?> requirement)) {
            return Map.of();
        }
        Map<String, String> normalized = new LinkedHashMap<>();
        requirement.forEach((key, value) -> {
            if (key == null || String.valueOf(key).isBlank() || value == null) {
                return;
            }
            normalized.put(String.valueOf(key).trim(), String.valueOf(value).trim());
        });
        return Map.copyOf(normalized);
    }
}
