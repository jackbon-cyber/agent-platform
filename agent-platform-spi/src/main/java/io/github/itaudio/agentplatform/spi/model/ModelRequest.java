package io.github.itaudio.agentplatform.spi.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型补全请求 —— 第 7 层模型提供方的入参。
 *
 * <p><b>为什么请求里带「模型标识」而不是把模型绑定在实现上</b>：
 * 一个模型提供方实现通常服务多个模型（同一厂商的不同型号），
 * 而「这次调用用哪个模型」是<b>业务决定</b>而非部署决定。
 * 把它作为入参，实现方就只承载「协议适配」这一件事。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现任何模型 SDK 的请求对象类型。
 *
 * @param modelKey    模型标识；不可为空白
 * @param systemPrompt 系统提示词；缺省时视为空串
 * @param userPrompt  用户提示词；不可为 {@code null}
 * @param toolNames   本次请求允许调用的工具名集合；缺省时视为空列表
 * @param options     实现方差异化选项；缺省时视为空映射
 */
public record ModelRequest(
        String modelKey,
        String systemPrompt,
        String userPrompt,
        List<String> toolNames,
        Map<String, Object> options) {

    /**
     * 规范化构造：校验必填字段、补齐可选字段并冻结集合。
     *
     * @throws IllegalArgumentException 模型标识为空白或用户提示词为 {@code null} 时抛出
     */
    public ModelRequest {
        if (modelKey == null || modelKey.isBlank()) {
            throw new IllegalArgumentException("模型标识不能为空");
        }
        if (userPrompt == null) {
            throw new IllegalArgumentException("用户提示词不能为空");
        }
        modelKey = modelKey.trim();
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        toolNames = toolNames == null ? List.of() : List.copyOf(toolNames);
        options = options == null ? Map.of() : copyPreservingOrder(options);
    }

    /**
     * 复制选项映射并保持插入顺序，同时冻结为不可变。
     *
     * <p><b>为什么不用 {@link Map#copyOf(Map)}</b>：
     * {@code Map.copyOf} 返回的映射<b>不保证插入顺序</b> ——
     * 它的迭代顺序由散列决定。
     * 选项映射最终会被序列化成协议请求体，
     * 顺序不稳定意味着<b>同一个逻辑请求每次序列化出的字节不同</b>，
     * 那会让请求去重、缓存与「相同请求应产生相同载荷」的预期全部落空。
     *
     * @param options 原始选项映射
     * @return 保持插入顺序的不可变选项映射
     */
    private static Map<String, Object> copyPreservingOrder(Map<String, Object> options) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(options));
    }

    /**
     * 以最少字段构造请求 —— 供只关心模型与用户提示词的调用方使用。
     *
     * @param modelKey   模型标识；不可为空白
     * @param userPrompt 用户提示词；不可为 {@code null}
     * @return 模型补全请求
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static ModelRequest of(String modelKey, String userPrompt) {
        return new ModelRequest(modelKey, "", userPrompt, List.of(), Map.of());
    }

    /**
     * 读取一个实现方差异化选项。
     *
     * @param key 选项键名
     * @return 选项取值；未设置时返回空
     */
    public java.util.Optional<Object> option(String key) {
        if (key == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(options.get(key));
    }

    /**
     * 构造一个带附加选项的新请求。
     *
     * @param extraOptions 附加选项；不可为 {@code null}
     * @return 合并后的新请求；原请求不变
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public ModelRequest withOptions(Map<String, Object> extraOptions) {
        if (extraOptions == null) {
            throw new IllegalArgumentException("附加选项不能为空");
        }
        Map<String, Object> merged = new LinkedHashMap<>(options);
        merged.putAll(extraOptions);
        return new ModelRequest(modelKey, systemPrompt, userPrompt, toolNames, merged);
    }
}
