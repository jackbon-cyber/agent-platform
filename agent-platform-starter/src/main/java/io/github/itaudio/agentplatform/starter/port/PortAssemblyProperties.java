package io.github.itaudio.agentplatform.starter.port;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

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

    /** 实现参数段在扁平属性键里的前缀。 */
    private static final String OPTIONS_PREFIX = PREFIX + ".";

    /** 端口标识与实现标识之间的分隔符 —— 扁平属性键里用点。 */
    private static final String PARAMETER_SEPARATOR = ".";

    /** 实现参数段名 —— 扁平属性键里端口段之后的那一段。 */
    private static final String OPTIONS_SEGMENT = "options";

    /**
     * 全部已知端口标识 —— 扁平属性键的切分依据。
     *
     * <p><b>为什么必须用已知清单而不是「按点数猜」</b>：
     * 端口标识与实现标识都含点，切分点猜错就会把参数归到错误的实现名下，
     * 而症状是「参数没生效」，不报错。
     * 用清单做前缀匹配，猜错的概率降为零。
     *
     * <p><b>为什么端口清单来自实现清单</b>：
     * 端口标识是「实现标识去掉实现名后缀」的结果 ——
     * 直接维护一份端口清单等于把同一份事实写两遍，两份必然漂移。
     */
    private static final List<String> KNOWN_PORT_IDS = List.copyOf(
            io.github.itaudio.agentplatform.spec.PortImplementationIds.byPort().keySet());

    /**
     * 全部已知实现标识 —— 扁平属性键的切分依据。
     *
     * <p><b>为什么用实现清单而不是端口清单的笛卡尔积</b>：
     * 端口标识与实现标识的对应关系由实现清单本身声明，
     * 在这里硬编码一份对应表等于把同一份事实写两遍 ——
     * 两份会漂移。因此这里只列「所有实现标识」，
     * 具体归属由前缀匹配的先后顺序自然确定
     * （实现标识比端口标识更长、更具体）。
     */
    private static final List<String> KNOWN_IMPLEMENTATION_IDS = List.copyOf(
            io.github.itaudio.agentplatform.spec.PortImplementationIds.all());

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
     * 用扁平属性源里的实现参数覆盖已解析的端口配置。
     *
     * <p><b>为什么需要这一步</b>：
     * {@code Binder} 把带点的键当成嵌套路径，
     * 而「实现标识」本身是带点的字符串（{@code loop.task.table.jdbc}）——
     * 它的点不是路径分隔符。
     * 因此嵌套绑定会把 {@code options.loop.task.table.jdbc.jdbc-url}
     * 拆成五层，得到的「实现标识」只剩 {@code loop}。
     *
     * <p><b>为什么是「替换」而不是「合并」</b>：
     * 嵌套绑定解析出来的那份是<b>被点号拆散的残留</b>
     * —— 它的实现标识是残缺的（{@code loop}），
     * 参数被埋进多层嵌套里。
     * 把残留与正确值合并，会让「实现标识被拆散」这件事
     * 以<b>部分参数可用</b>的形态残留下来：
     * 切到某实现时发现少一个参数，报错信息指向「参数缺失」，
     * 而真正的病因是「标识被拆了」。
     * 因此整体替换，让实现清单里的实现标识成为唯一事实。
     *
     * @param environment 配置环境
     * @return 补齐了实现参数的端口装配配置
     */
    public PortAssemblyProperties withFlatOptions(ConfigurableEnvironment environment) {
        if (environment == null) {
            return this;
        }
        Map<String, Map<String, Map<String, String>>> flat = flatOptionsOf(environment);
        if (flat.isEmpty()) {
            return this;
        }
        Map<String, PortProperties> enriched = new LinkedHashMap<>();
        for (Map.Entry<String, PortProperties> entry : ports.entrySet()) {
            PortProperties portProperties = entry.getValue();
            Map<String, Map<String, String>> portFlat = flat.get(entry.getKey());
            enriched.put(entry.getKey(),
                    portFlat == null ? portProperties : portProperties.withOptions(portFlat));
        }
        return new PortAssemblyProperties(enriched);
    }

    /**
     * 从扁平属性源里解析「端口标识 → 实现标识 → 参数」。
     *
     * @param environment 配置环境
     * @return 扁平解析出的实现参数；没有可枚举属性源时返回空映射
     */
    private static Map<String, Map<String, Map<String, String>>> flatOptionsOf(
            ConfigurableEnvironment environment) {
        Map<String, Map<String, Map<String, String>>> flat = new LinkedHashMap<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String propertyName : enumerable.getPropertyNames()) {
                parseFlatOptionKey(propertyName, environment, flat);
            }
        }
        return flat;
    }

    /**
     * 解析一条扁平属性键 —— 把端口标识、实现标识与参数名从键里切出来。
     *
     * @param propertyName 属性键
     * @param environment  配置环境
     * @param flat         解析结果累加器
     */
    private static void parseFlatOptionKey(
            String propertyName,
            ConfigurableEnvironment environment,
            Map<String, Map<String, Map<String, String>>> flat) {
        if (propertyName == null || !propertyName.startsWith(OPTIONS_PREFIX)) {
            return;
        }
        String remainder = propertyName.substring(OPTIONS_PREFIX.length());
        for (String portId : KNOWN_PORT_IDS) {
            // 扁平属性键里的端口段是<b>配置键形态</b>（短横线），
            // 而实现标识段是<b>原样</b>（点号）——
            // 两者的书写形态不同，因为只有端口段被 Spring 的 kebab 规则约束过。
            String portPrefix = configKeyOf(portId) + PARAMETER_SEPARATOR;
            if (!remainder.startsWith(portPrefix)) {
                continue;
            }
            String afterPort = remainder.substring(portPrefix.length());
            // 端口段之后还有一段 {@code options} —— 它是配置的<b>结构段</b>，
            // 描述「下面这一层是实现参数」，不属于实现标识的一部分。
            if (!afterPort.startsWith(OPTIONS_SEGMENT + PARAMETER_SEPARATOR)) {
                return;
            }
            afterPort = afterPort.substring(OPTIONS_SEGMENT.length() + 1);
            for (String implementationId : KNOWN_IMPLEMENTATION_IDS) {
                String implementationPrefix = implementationId + PARAMETER_SEPARATOR;
                if (!afterPort.startsWith(implementationPrefix)) {
                    continue;
                }
                String parameterName = afterPort.substring(implementationPrefix.length());
                if (parameterName.isEmpty()) {
                    return;
                }
                Object value = environment.getProperty(propertyName);
                if (value == null) {
                    return;
                }
                flat.computeIfAbsent(portId, key -> new LinkedHashMap<>())
                        .computeIfAbsent(implementationId, key -> new LinkedHashMap<>())
                        .put(parameterName, value.toString());
                return;
            }
        }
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
     * <p><b>为什么全部点都换成短横线</b>：
     * 与 {@link #portIdOf(String)} 对称 ——
     * 端口标识是 {@code dot.case}，配置键是 {@code kebab-case}，
     * 每个点都是段边界，因此每个点都要换。
     * 三段端口（{@code loop.task.table}）才能得到正确的
     * {@code loop-task-table}。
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
     * <p><b>为什么把<b>全部</b>短横线换成点</b>：
     * 端口标识是 {@code dot.case}，配置键是 {@code kebab-case} ——
     * 两者是<b>同一串词</b>的两种书写方式，不是「首段 + 修饰后缀」的结构。
     * 因此每个短横线都对应一个段边界，<b>全部</b>都要换。
     *
     * <p><b>为什么这不是缺陷（曾经的怀疑）</b>：
     * 「只换首个短横线」的规则只对<b>两段</b>端口标识成立
     * （{@code message-bus} → {@code message.bus}）。
     * 但闭环的两条端口是<b>三段</b>的：
     * {@code loop.task.table} → {@code loop-task-table}，
     * {@code loop.git.platform} → {@code loop-git-platform}。
     * 只换首个短横线会得到 {@code loop.task-table} ——
     * 与真实端口标识 {@code loop.task.table} 对不上，
     * 于是该端口的配置<b>整段不生效</b>，
     * 而症状是「配置明明写了，跑起来却是降级实现」。
     *
     * <p><b>为什么换全部不会误伤实现名后缀</b>：
     * 实现名不参与端口标识的转换 ——
     * 它是 {@code options} 下的<b>键</b>（{@code loop.task.table.jdbc}），
     * 而不是端口配置键。
     * 端口配置键里的每个短横线都必然是段边界，没有例外。
     *
     * @param configKey 配置键
     * @return 端口标识
     */
    public static String portIdOf(String configKey) {
        if (configKey == null || configKey.isBlank()) {
            throw new IllegalArgumentException("端口配置键不能为空");
        }
        return configKey.trim().replace(CONFIG_KEY_SEPARATOR, PORT_ID_SEPARATOR);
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
