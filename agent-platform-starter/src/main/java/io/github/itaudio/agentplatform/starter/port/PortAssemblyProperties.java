package io.github.itaudio.agentplatform.starter.port;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 端口装配配置 —— 配置前缀 {@code agent-platform.ports}。
 *
 * <p><b>它回答的是「这个端口用哪个实现、那个实现怎么连」</b>：
 * 实现标识决定「选谁」，实现专属参数决定「怎么连」。
 *
 * <p><b>配置示例</b>：
 * <pre>{@code
 * agent-platform:
 *   ports:
 *     message-bus:
 *       implementation: message.bus.kafka
 *       options:
 *         message.bus.kafka:
 *           bootstrap-servers: kafka-1:9092,kafka-2:9092
 *     model-provider:
 *       implementation: model.provider.http
 *       options:
 *         model.provider.http:
 *           endpoint: https://llm.internal/v1/chat/completions
 *           api-key: ${LLM_API_KEY}
 * }</pre>
 *
 * <p><b>为什么参数放在实现下面而不是端口下面</b>：
 * 参数是<b>实现</b>的属性，不是端口的属性 ——
 * {@code message.bus} 端口的 Kafka 实现要 broker 地址，
 * 但它的内存实现一个参数都不要。
 * 把参数挂在实现下，切换实现时旧实现的参数自然失效。
 *
 * <p><b>配置键 ↔ 端口标识的映射</b>：
 * 配置键用 {@code kebab-case}（{@code message-bus}），
 * 端口标识用 {@code dot.case}（{@code message.bus}）——
 * 两者按「短横线 ↔ 点」互相转换，转换规则在本类集中定义，
 * 不散落到各处。
 *
 * <p><b>为什么不由 {@code @ConfigurationProperties} 直接绑定</b>：
 * Spring Boot 的 JavaBean 绑定器<b>不处理 {@code Map<String, 复杂类型>} 组件</b> ——
 * 属性处理时泛型信息已经丢失，绑定器会<b>静默跳过</b>这个属性。
 * 症状是「配置写了却完全没生效」，且没有任何提示指向「形状不对」。
 * 本类因此改为从<b>已绑好的原始结构</b>显式解析 ——
 * 解析规则集中在一处，读起来比隐式绑定更清楚，
 * 绑不出来时也能立刻看出是哪一段结构没认出来。
 */
public final class PortAssemblyProperties {

    /** 端口配置前缀。 */
    public static final String PREFIX = "agent-platform.ports";

    /** 端口标识分隔符 —— 配置键用短横线，端口标识用点。 */
    private static final String PORT_ID_SEPARATOR = ".";

    /** 配置键分隔符 —— 配置键用短横线。 */
    private static final String CONFIG_KEY_SEPARATOR = "-";

    /** 端口标识 → 该端口的配置。 */
    private final Map<String, PortProperties> ports;

    /**
     * 以已解析的端口配置构造。
     *
     * @param ports 端口标识 → 该端口的配置
     */
    private PortAssemblyProperties(Map<String, PortProperties> ports) {
        this.ports = Map.copyOf(ports);
    }

    /**
     * 从原始配置结构解析端口装配配置。
     *
     * <p><b>为什么显式解析而不是靠绑定器</b>：
     * 绑定器对 {@code Map<String, 复杂类型>} 组件会静默跳过（见类注释）。
     * 显式解析让「配置结构长什么样」这件事变成代码里看得见的逻辑 ——
     * 认不出来的结构会在这里被跳过，
     * 而跳过之后端口就会走默认实现，不会「看起来配了却没生效」。
     *
     * @param raw 原始配置结构；形如 {@code {message-bus: {implementation: ..., options: {...}}}}
     * @return 端口装配配置
     */
    public static PortAssemblyProperties from(Map<String, Object> raw) {
        Map<String, PortProperties> parsed = new LinkedHashMap<>();
        if (raw == null) {
            return new PortAssemblyProperties(parsed);
        }
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            String configKey = entry.getKey();
            if (configKey == null || configKey.isBlank()) {
                continue;
            }
            PortProperties portProperties = PortProperties.from(entry.getValue());
            if (portProperties == null) {
                continue;
            }
            parsed.put(portIdOf(configKey), portProperties);
        }
        return new PortAssemblyProperties(parsed);
    }

    /**
     * 构造空的端口装配配置。
     *
     * @return 空配置
     */
    public static PortAssemblyProperties empty() {
        return new PortAssemblyProperties(Map.of());
    }

    /**
     * 取指定端口的配置。
     *
     * @param portId 端口标识（如 {@code message.bus}）
     * @return 端口配置；未配置时返回空配置
     */
    public PortProperties portOf(String portId) {
        if (portId == null || portId.isBlank()) {
            return PortProperties.empty();
        }
        PortProperties properties = ports.get(portId.trim());
        return properties == null ? PortProperties.empty() : properties;
    }

    /**
     * 返回全部已配置的端口标识。
     *
     * @return 端口标识集合；未配置任何端口时返回空集合
     */
    public Set<String> configuredPortIds() {
        return Set.copyOf(ports.keySet());
    }

    /**
     * 把端口标识转换为配置键 —— {@code message.bus} → {@code message-bus}。
     *
     * @param portId 端口标识
     * @return 配置键
     */
    public static String configKeyOf(String portId) {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        return portId.trim().replace(PORT_ID_SEPARATOR, CONFIG_KEY_SEPARATOR);
    }

    /**
     * 把配置键转换为端口标识 —— {@code message-bus} → {@code message.bus}。
     *
     * <p><b>为什么按首个短横线切分</b>：
     * 端口标识本身是 {@code dot.case}（如 {@code knowledge.retriever}），
     * 配置键是 {@code kebab-case}（如 {@code knowledge-retriever}）。
     * 因此只需把<b>第一个</b>短横线换成点，
     * 其余短横线原样保留（{@code local-lexical} 这类实现名后缀不受影响）。
     *
     * @param configKey 配置键
     * @return 端口标识
     */
    public static String portIdOf(String configKey) {
        if (configKey == null || configKey.isBlank()) {
            throw new IllegalArgumentException("端口配置键不能为空");
        }
        return configKey.trim().replaceFirst(CONFIG_KEY_SEPARATOR, PORT_ID_SEPARATOR);
    }

    /**
     * 取全部「端口标识 → 实现标识」的显式配置。
     *
     * <p><b>这是端口解析器的「显式配置」输入</b>：
     * 端口解析器按「显式配置 &gt; 定义声明 &gt; 默认实现 &gt; 降级实现」四级优先级选实现，
     * 这一项就是最高那一级。
     *
     * @return 端口标识 → 实现标识的映射；未显式指定任何实现时返回空映射
     */
    public Map<String, String> explicitImplementations() {
        Map<String, String> explicit = new LinkedHashMap<>();
        ports.forEach((portId, portProperties) -> {
            String implementationId = portProperties.implementation();
            if (implementationId != null && !implementationId.isBlank()) {
                explicit.put(portId, implementationId);
            }
        });
        return Map.copyOf(explicit);
    }

    /**
     * 取某实现的部署参数。
     *
     * @param portId          端口标识
     * @param implementationId 实现标识
     * @return 参数映射；未配置时返回空映射
     */
    public Map<String, String> parametersOf(String portId, String implementationId) {
        return portOf(portId).optionsOf(implementationId);
    }

    /**
     * 取某实现的必填参数是否齐备。
     *
     * @param portId          端口标识
     * @param implementationId 实现标识
     * @param requiredKeys    必填参数键清单
     * @return 缺失的参数键清单；全部齐备时返回空列表
     */
    public List<String> missingParametersOf(
            String portId, String implementationId, List<String> requiredKeys) {
        Map<String, String> parameters = parametersOf(portId, implementationId);
        List<String> missing = new ArrayList<>();
        for (String requiredKey : requiredKeys) {
            String value = parameters.get(requiredKey);
            if (value == null || value.isBlank()) {
                missing.add(requiredKey);
            }
        }
        return List.copyOf(missing);
    }
}
