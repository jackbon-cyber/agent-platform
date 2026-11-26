package io.github.itaudio.agentplatform.adapter.model.bridge;

import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelCreationContext;
import io.agentscope.core.model.ModelRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 模型桥接注册器 —— 把平台模型接到框架的模型注册表上。
 *
 * <p><b>它补上的正是那条缺口</b>：平台的模型提供方实现的是
 * 平台自己的 {@code ModelProviderPort}，智能体执行走的是框架的
 * {@link ModelRegistry} —— 两条通路此前没有桥接，
 * 平台自有模型实现（{@code HttpModelProvider} 的可配置 base URL、
 * {@code FixedResponseModelProvider} 的降级响应）因此<b>用不上</b>。
 *
 * <p><b>为什么用工厂而不是直接注册实例</b>：
 * {@link ModelRegistry#registerFactory(String, ModelRegistry.ContextModelFactory)}
 * 接受一个<b>按需创建</b>的工厂 ——
 * 框架在真正解析模型时才创建实例，而不是注册时。
 * 这让「注册」本身不产生任何外部依赖：
 * 注册一个指向不可达服务的模型<b>不会在注册期失败</b>，
 * 失败推迟到实际调用时 ——
 * 那才是「服务不可用」真正应该暴露的时刻。
 *
 * <p><b>框架的创建期上下文如何传到平台侧</b>：
 * 框架在解析模型时会把 {@link ModelCreationContext} 交给工厂，
 * 它携带 {@code apiKey} / {@code baseUrl} 等创建期参数。
 * 本类把这些参数<b>折叠进补全请求的选项</b>，
 * 由平台侧的网关与提供方读取 ——
 * 这样「框架侧配置了 base URL、平台侧 provider 也能读到」这件事成立。
 *
 * <p><b>降级链是什么</b>：<b>模型提供方标识</b>序列
 * （如 {@code model.provider.http} → {@code model.provider.fixed}），
 * 不是模型标识（如 {@code openai:gpt-4.1}）。
 * 两者是不同的命名空间 ——
 * {@link AiGatewayPort#route} 按<b>提供方标识</b>匹配实现，
 * 而模型标识是「请求本次用哪个模型」的参数，
 * 它走 {@link ModelRequest#modelKey()} 与请求选项，不参与链路匹配。
 * 混用会让网关「链上全部提供方均不可用」——
 * 因为链上的每一项在网关那里都找不到对应实现。
 *
 * <p><b>框架类型不出 adapter 包</b>：
 * 本类的<b>公开方法签名只出现平台类型与字符串</b>，
 * 框架类型仅出现在方法体内部 ——
 * 边界规则（由 {@code AdapterBoundaryTest} 守护）因此依然成立。
 */
public final class ModelBridgeRegistrar {

    /**
     * 禁止实例化 —— 本类是纯静态入口。
     */
    private ModelBridgeRegistrar() {
    }

    /**
     * 把平台模型注册到框架的模型注册表。
     *
     * <p><b>幂等</b>：同名模型重复注册时，框架保留先注册的那一个。
     * 重复调用本方法不会让行为漂移。
     *
     * @param gateway       AI 网关；不可为 {@code null}
     * @param modelId       框架侧模型标识（形如 {@code openai:gpt-4.1}）；不可为空白
     * @param providerChain 降级链（<b>模型提供方标识</b>序列）；不可为 {@code null} 且不可为空
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static void register(
            AiGatewayPort gateway, String modelId, List<String> providerChain) {
        if (gateway == null) {
            throw new IllegalArgumentException("AI 网关不能为空");
        }
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("模型标识不能为空");
        }
        if (providerChain == null || providerChain.isEmpty()) {
            throw new IllegalArgumentException("降级链不能为空 —— 没有可尝试的模型提供方");
        }
        List<String> chain = normalizeChain(providerChain);
        // 注册的是「带上下文的工厂」—— 框架解析模型时才会创建实例，
        // 并把创建期上下文（apiKey / baseUrl 等）交给工厂。
        ModelRegistry.registerFactory(
                modelId.trim(),
                (name, context) -> new PlatformModelBridge(gateway, chain, name, contextOptions(context)));
    }

    /**
     * 从框架的创建期上下文里提取可传给平台侧的参数。
     *
     * <p><b>为什么折叠成请求选项而不是另开通道</b>：
     * 平台端口契约里，{@code ModelRequest.options} 是唯一承载
     * 「本次调用的可变参数」的位置。
     * 另开一条通道就得改 {@code ModelProviderPort} 契约 ——
     * 而契约变更会波及全部提供方实现，代价远大于收益。
     *
     * @param context 框架创建期上下文；可为 {@code null}
     * @return 请求选项；无可传递项时为空映射
     */
    private static Map<String, Object> contextOptions(ModelCreationContext context) {
        Map<String, Object> options = new LinkedHashMap<>();
        if (context == null) {
            return options;
        }
        putIfPresent(options, "apiKey", context.getApiKey());
        putIfPresent(options, "baseUrl", context.getBaseUrl());
        putIfPresent(options, "endpointPath", context.getEndpointPath());
        return options;
    }

    /**
     * 把非空值放入映射。
     *
     * @param target 目标映射
     * @param key    键
     * @param value  值；为 {@code null} 时跳过
     */
    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value == null) {
            return;
        }
        // 上下文参数都是字符串形态 —— 非字符串值（如布尔开关）没有对应语义，
        // 直接按字符串处理即可，不必为它引入类型分支。
        String text = String.valueOf(value).trim();
        if (!text.isEmpty()) {
            target.put(key, text);
        }
    }

    /**
     * 规整降级链 —— 保证链上没有重复项与空项。
     *
     * <p><b>为什么去重</b>：链上出现同一个提供方两次，
     * 意味着同一个实现会被调用两次 ——
     * 第一次失败、第二次必然也失败，纯粹浪费时间，
     * 且让「失败原因」列表里出现重复条目，排障时容易误判。
     *
     * @param providerChain 原始降级链
     * @return 规整后的降级链
     */
    static List<String> normalizeChain(List<String> providerChain) {
        Set<String> unique = new LinkedHashSet<>();
        for (String candidate : providerChain) {
            if (candidate == null || candidate.isBlank()) {
                continue;
            }
            unique.add(candidate.trim());
        }
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("降级链不能为空 —— 没有可尝试的模型提供方");
        }
        return List.copyOf(unique);
    }
}
