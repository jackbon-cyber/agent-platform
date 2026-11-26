package io.github.itaudio.agentplatform.core.capability;

import io.github.itaudio.agentplatform.adapter.model.bridge.ModelBridgeRegistrar;
import io.github.itaudio.agentplatform.adapter.model.http.HttpModelProvider;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 模型装配接线 —— 把平台自有模型接到智能体的执行路径上。
 *
 * <p><b>它补上的正是那条缺口</b>：
 * 平台的模型提供方（{@code HttpModelProvider} /
 * {@code FixedResponseModelProvider}）实现的是平台自己的
 * {@code ModelProviderPort}，而智能体执行走的是框架的模型注册表 ——
 * 两条通路此前<b>没有桥接</b>，
 * 平台自有的可配置 base URL 与降级响应因此<b>用不上</b>。
 *
 * <p><b>为什么装配期要做这件事</b>：
 * 框架在<b>装配期</b>就会解析模型标识
 * （{@code HarnessAgent.Builder.model(String)} 即时解析）——
 * 那时若框架注册表里没有这个模型，装配直接失败。
 * 因此「注册」必须发生在装配之前，而不是首次调用时。
 *
 * <p><b>降级链怎么来</b>：
 * <ol>
 *   <li><b>提供方标识</b>来自端口解析结果 ——
 *       本次装配选中了 {@code model.provider} 端口的哪个实现；
 *       降级实现（{@code model.provider.fixed}）排在链尾，
 *       于是「主服务不可用 → 降级响应」这条路径<b>自动生效</b>；</li>
 *   <li>链上每一项都是<b>提供方标识</b>，不是模型标识 ——
 *       两者是不同的命名空间，混用会让网关报「链上全部提供方均不可用」。</li>
 * </ol>
 *
 * <p><b>为什么不给「降级模型」单独一条链</b>：
 * 平台端口契约里「哪个提供方服务哪个模型」由网关与提供方实现决定，
 * 平台不维护第二张映射表 ——
 * 维护两张表必然漂移，而漂移的症状是「配置了降级却不降级」。
 *
 * <p><b>零框架类型外泄</b>：本类只用平台自己的类型，
 * 框架侧的类型仅出现在 {@code ModelBridgeRegistrar} 内部。
 */
public final class ModelAssemblyWiring {

    /** 模型端口标识 —— 平台的模型提供方都挂在这个端口下。 */
    public static final String MODEL_PROVIDER_PORT_ID = HttpModelProvider.PORT_ID;

    /**
     * 禁止实例化 —— 本类是纯静态入口。
     */
    private ModelAssemblyWiring() {
    }

    /**
     * 把本次装配选中的模型提供方注册进框架的模型注册表。
     *
     * <p><b>没有选中任何模型端口时不做任何事</b>：
     * 未声明 {@code model.provider} 端口的部署，
     * 应当继续用框架自带的厂商扩展 ——
     * 强行注册一个降级模型会<b>顶替</b>框架的解析结果，
     * 让「没配模型」变成「静默用降级模型」，那是不该发生的降级。
     *
     * @param gateway     AI 网关；不可为 {@code null}
     * @param modelId     框架侧模型标识；不可为空白
     * @param resolutions 本次装配的端口解析结果；不可为 {@code null}
     * @return 注册进框架的模型标识；未注册时返回 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public static String registerModelBridge(
            AiGatewayPort gateway,
            String modelId,
            List<PortResolution> resolutions) {
        if (gateway == null) {
            throw new IllegalArgumentException("AI 网关不能为空");
        }
        if (modelId == null || modelId.isBlank()) {
            throw new IllegalArgumentException("模型标识不能为空");
        }
        if (resolutions == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        List<String> providerChain = providerChainOf(resolutions);
        if (providerChain.isEmpty()) {
            // 未选中模型端口 —— 交回框架自带的厂商扩展，不做静默替换。
            return null;
        }
        ModelBridgeRegistrar.register(gateway, modelId.trim(), providerChain);
        return modelId.trim();
    }

    /**
     * 从端口解析结果里取出模型提供方标识序列。
     *
     * <p><b>顺序即优先级</b>：端口解析结果已按装配期的选择顺序排列，
     * 降级实现排在链尾 ——
     * 这正是「主服务不可用时自动降级」的来源。
     *
     * <p><b>为什么这里不碰实例供给</b>：
     * 提供方的<b>实例</b>由 {@link AiGatewayPort} 持有 ——
     * 网关构造时就被喂进了一组提供方，按标识匹配。
     * 装配期再从端口注册表取一遍实例只会造出<b>第二份</b>提供方，
     * 降级链上的标识匹配到的仍是网关那份 ——
     * 多出来的那份毫无用处，却让人以为「装配期构造的实例会生效」。
     *
     * @param resolutions 端口解析结果
     * @return 提供方标识序列；未选中模型端口时为空
     */
    private static List<String> providerChainOf(List<PortResolution> resolutions) {
        Set<String> chain = new LinkedHashSet<>();
        for (PortResolution resolution : resolutions) {
            if (resolution == null) {
                continue;
            }
            if (!MODEL_PROVIDER_PORT_ID.equals(resolution.portId())) {
                continue;
            }
            chain.add(resolution.implementationId());
        }
        return chain.isEmpty() ? List.of() : List.copyOf(chain);
    }
}
