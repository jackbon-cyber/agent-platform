package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.spi.capability.CapabilityContext;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import java.util.Map;

/**
 * 能力配置读取器 —— 让能力读到<b>自己</b>的配置。
 *
 * <p><b>为什么需要它</b>：{@link CapabilityContext} 没有「我的配置」访问器，
 * 而配置写在定义的 {@link CapabilitySpec#config()} 里。
 * 契约层 {@code CapabilityContext} 是<b>零技术栈</b>的，
 * 让它直接返回 {@code CapabilitySpec} 会把定义模型的类型带进契约；
 * 而让每个能力各自写一遍「遍历 spec.capabilities() 找自己」又是重复代码。
 *
 * <p><b>本类的选择</b>：在 core 内部提供一个静态读取器，
 * 由能力用<b>自己的标识</b>去取配置。
 * 契约层（{@code spi}）<b>不改动</b> —— 配置读取是实现细节，不是契约义务；
 * core 依赖 spec 已经成立（{@code agent-platform-core/pom.xml}），
 * 依赖方向仍是 spi ← spec ← core。
 *
 * <p><b>取值口径</b>：只取<b>第一条</b>标识匹配的能力声明 ——
 * 定义中重复声明同一能力属定义错误，由校验器负责拒绝，
 * 此处不做「合并多条」的隐式行为。
 */
public final class CapabilityConfigs {

    private CapabilityConfigs() {
    }

    /**
     * 读取指定能力在定义中的配置。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @return 配置映射；能力未声明或配置为空时返回空映射
     * @throws IllegalArgumentException 能力标识为空白时抛出
     */
    public static Map<String, Object> of(CapabilityContext context, String capabilityId) {
        if (capabilityId == null || capabilityId.isBlank()) {
            throw new IllegalArgumentException("能力标识不能为空");
        }
        if (context == null) {
            return Map.of();
        }
        AgentSpec spec = context.spec();
        if (spec == null) {
            return Map.of();
        }
        for (CapabilitySpec capabilitySpec : spec.capabilities()) {
            if (capabilitySpec != null && capabilityId.equals(capabilitySpec.id())) {
                return capabilitySpec.config();
            }
        }
        return Map.of();
    }

    /**
     * 读取指定配置项的整数值。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @param key 配置键
     * @param defaultValue 缺省值
     * @return 整数值；未配置或不可解析时返回缺省值
     */
    public static int intValue(
            CapabilityContext context, String capabilityId, String key, int defaultValue) {
        Integer value = optionalIntValue(context, capabilityId, key);
        return value == null ? defaultValue : value;
    }

    /**
     * 读取指定配置项的整数值，缺省与「显式配置 0」可区分。
     *
     * <p>能力的配置校验需要区分「未配置」（放行）与「配置为 0」（拒绝），
     * 因此提供一个返回 {@link Integer} 的重载：
     * 未配置时返回 {@code null}。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @param key 配置键
     * @return 整数值；未配置或不可解析时返回 {@code null}
     */
    public static Integer optionalIntValue(
            CapabilityContext context, String capabilityId, String key) {
        Object value = of(context, capabilityId).get(key);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text.trim());
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return null;
    }

    /**
     * 读取指定配置项的字符串值。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @param key 配置键
     * @param defaultValue 缺省值
     * @return 字符串值；未配置时返回缺省值
     */
    public static String stringValue(
            CapabilityContext context, String capabilityId, String key, String defaultValue) {
        Object value = of(context, capabilityId).get(key);
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? defaultValue : text;
    }

    /**
     * 读取指定配置项的浮点值，缺省与「显式配置 0」可区分。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @param key 配置键
     * @return 浮点值；未配置或不可解析时返回 {@code null}
     */
    public static Double optionalDoubleValue(
            CapabilityContext context, String capabilityId, String key) {
        Object value = of(context, capabilityId).get(key);
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException exception) {
                return null;
            }
        }
        return null;
    }

    /**
     * 读取指定配置项的布尔值。
     *
     * <p><b>为什么不提供「缺省与显式 false 可区分」的重载</b>：
     * 布尔值只有两个取值，「未配置」与「显式 false」在语义上没有区别 ——
     * 两者都意味着「这件事不开启」。需要区分的是「显式 true」，
     * 本方法在配置为 {@code true} 时返回 {@code true}，其余一律回落缺省值。
     *
     * @param context 能力执行上下文
     * @param capabilityId 能力标识
     * @param key 配置键
     * @param defaultValue 缺省值
     * @return 布尔值；未配置或不可解析时返回缺省值
     */
    public static boolean booleanValue(
            CapabilityContext context, String capabilityId, String key, boolean defaultValue) {
        Object value = of(context, capabilityId).get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof String text) {
            String trimmed = text.trim();
            if ("true".equalsIgnoreCase(trimmed)) {
                return true;
            }
            if ("false".equalsIgnoreCase(trimmed)) {
                return false;
            }
            return defaultValue;
        }
        return defaultValue;
    }
}
