package io.github.itaudio.agentplatform.starter.port;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个端口的装配配置 —— 「用哪个实现」与「那个实现怎么连」。
 *
 * <p><b>两个层次不能混</b>：
 * {@link #implementation()} 回答「选谁」，
 * {@link #options()} 回答「怎么连」。
 * 混在一起会让「切换实现」变成「把上一实现的参数也改一遍」——
 * 而旧实现的参数对新实现多半是无意义的。
 *
 * <p><b>参数按实现名分组</b>：
 * {@code options} 的键是「实现标识」，值是该实现需要的参数。
 * 这样 {@code message.bus.kafka.bootstrap-servers} 这类参数天然归属于
 * {@code message.bus.kafka} 实现，不会被别的实现的同名参数混淆。
 */
public final class PortProperties {

    /** 显式指定的实现标识；未指定时为 {@code null}。 */
    private final String implementation;

    /** 实现标识 → 该实现的参数。 */
    private final Map<String, Map<String, String>> options;

    /**
     * 以给定内容构造。
     *
     * @param implementation 显式指定的实现标识；未指定时为 {@code null}
     * @param options        实现标识 → 该实现的参数
     */
    private PortProperties(String implementation, Map<String, Map<String, String>> options) {
        this.implementation = implementation;
        this.options = Map.copyOf(options);
    }

    /**
     * 从原始配置结构解析端口配置。
     *
     * @param raw 原始结构；形如 {@code {implementation: ..., options: {...}}}
     * @return 端口配置；结构不是映射时返回 {@code null}（表示这一段配置无法识别）
     */
    static PortProperties from(Object raw) {
        if (!(raw instanceof Map<?, ?> rawMap)) {
            return null;
        }
        String implementation = null;
        Object implementationValue = rawMap.get("implementation");
        if (implementationValue != null) {
            implementation = implementationValue.toString().trim();
            if (implementation.isEmpty()) {
                implementation = null;
            }
        }
        return new PortProperties(implementation, parseOptions(rawMap.get("options")));
    }

    /**
     * 解析「实现标识 → 参数」分组。
     *
     * <p><b>为什么逐层判型</b>：
     * 原始结构来自配置源，值的类型取决于它是怎么写出来的 ——
     * 标量值是字符串，嵌套映射是映射。
     * 这里逐层判型，把「结构不对」变成「这一层不参与」，
     * 而不是抛一个难以定位的转换异常。
     *
     * @param raw 原始结构
     * @return 实现标识 → 参数映射
     */
    private static Map<String, Map<String, String>> parseOptions(Object raw) {
        Map<String, Map<String, String>> parsed = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> rawMap)) {
            return parsed;
        }
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (entry.getKey() == null || !(entry.getValue() instanceof Map<?, ?> parameters)) {
                continue;
            }
            Map<String, String> parameterValues = new LinkedHashMap<>();
            for (Map.Entry<?, ?> parameter : parameters.entrySet()) {
                if (parameter.getKey() == null || parameter.getValue() == null) {
                    continue;
                }
                parameterValues.put(
                        parameter.getKey().toString(),
                        parameter.getValue().toString());
            }
            parsed.put(entry.getKey().toString(), Map.copyOf(parameterValues));
        }
        return parsed;
    }

    /**
     * 构造空的端口配置。
     *
     * @return 空配置
     */
    public static PortProperties empty() {
        return new PortProperties(null, Map.of());
    }

    /**
     * 取显式指定的实现标识。
     *
     * @return 实现标识；未指定时返回 {@code null}
     */
    public String implementation() {
        return implementation;
    }

    /**
     * 取全部实现的参数。
     *
     * @return 实现标识 → 该实现的参数
     */
    public Map<String, Map<String, String>> options() {
        return options;
    }

    /**
     * 取指定实现的参数。
     *
     * @param implementationId 实现标识
     * @return 参数映射；未配置该实现时返回空映射
     */
    public Map<String, String> optionsOf(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            return Map.of();
        }
        Map<String, String> parameters = options.get(implementationId.trim());
        return parameters == null ? Map.of() : parameters;
    }

    /**
     * 取指定实现的单个参数。
     *
     * @param implementationId 实现标识
     * @param parameterKey      参数键
     * @return 参数值；未配置时返回 {@code null}
     */
    public String parameterOf(String implementationId, String parameterKey) {
        if (parameterKey == null || parameterKey.isBlank()) {
            return null;
        }
        return optionsOf(implementationId).get(parameterKey.trim());
    }

    /**
     * 取指定实现的参数列表 —— 用于形如「多个 broker 地址」的场景。
     *
     * <p><b>为什么按逗号分隔</b>：
     * broker 地址列表在 YAML 里写成数组最自然，
     * 但绑定成字符串映射后只能是标量 ——
     * 用逗号分隔是在「配置能绑成映射」与「语义仍然清楚」之间的折中。
     *
     * @param implementationId 实现标识
     * @param parameterKey      参数键
     * @return 参数值列表；未配置时返回空列表
     */
    public List<String> parameterListOf(String implementationId, String parameterKey) {
        String value = parameterOf(implementationId, parameterKey);
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> values = new java.util.ArrayList<>();
        for (String item : value.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return List.copyOf(values);
    }
}
