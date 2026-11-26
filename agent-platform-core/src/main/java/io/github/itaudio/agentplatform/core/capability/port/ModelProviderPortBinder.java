package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.ModelAssemblyWiring;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * 模型供给端口的绑定器 —— 把 {@code model.provider} 端口接到
 * 框架的模型注册表（经由 {@link ModelAssemblyWiring}）。
 *
 * <p><b>绑定的职责</b>：
 * {@code model.provider} 端口的实现（如 {@code HttpModelProvider}）
 * 实现平台自己的 {@link ModelProviderPort}；
 * 框架执行用的是框架自己的 {@code io.agentscope.core.model.Model}。
 * 两者之间需要一座桥 ——
 * 本绑定器负责<b>提取路由链信息</b>，
 * 交给已有的 {@link ModelAssemblyWiring} 完成<b>框架注册表的接线</b>。
 *
 * <p><b>为什么不直接在 DefaultCapabilityWiring 里调用 ModelBridgeRegistrar</b>：
 * {@code model.provider} 是 15 个端口之一，
 * 而 {@code model.provider} 的降级链等细节是<b>装配策略</b>而非<b>能力策略</b>；
 * 把降级链拎出来让本绑定器决定 ——
 * 新增端口时不必改 {@code DefaultCapabilityWiring}，
 * 而是在本绑定器加一个方法。
 *
 * <p><b>能力侧标识</b>：直接使用端口实现标识（无前缀），
 * 例如 {@code model.provider.http}。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约
 * （框架类型仅出现在方法体、不出现在签名，遵守边界规则）。
 */
public final class ModelProviderPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "框架模型注册表（经由 ModelAssemblyWiring）";

    /** 能力标识 —— 模型桥接归属于全部能力共同使用的模型执行路径。 */
    public static final String CAPABILITY_ID = "model.provider";

    @Override
    public String portId() {
        return ModelProviderPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(ModelProviderPort.PORT_ID);
    }

    @Override
    public Optional<PortBindingResult> bind(
            PortResolution resolution, PortBindingContext context) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("端口绑定上下文不能为空");
        }
        // 本绑定器不获取任何能力侧「注册表」 ——
        // 模型绑定走框架注册表，不走能力侧注册表。
        // 返回「未绑定」而不是「错误」，明确这个端口在能力侧没有落点。
        return Optional.empty();
    }

    /**
     * 把本次装配选中的模型提供方组装成 AI 网关。
     *
     * <p><b>为什么网关在装配期构造</b>：
     * 网关持有的是「一组提供方实例」，
     * 而提供方实例由端口注册表供给 ——
     * 装配期才拿得到。运行期再构造会造出<b>第二份</b>提供方，
     * 降级链上的标识匹配到的仍是网关那份 ——
     * 多出来的那份毫无用处，却让人以为「装配期构造的实例会生效」。
     *
     * <p><b>顺序即优先级</b>：
     * 端口解析结果已按装配期的选择顺序排列，
     * 降级实现排在链尾 ——
     * 这正是「主服务不可用时自动降级」的来源。
     *
     * @param gatewayFactory 网关工厂 —— 由部署侧提供
     * @param context        绑定上下文 —— 实例供给来源
     * @param resolutions    本次装配的端口解析结果
     * @return AI 网关；未选中模型端口时返回空
     * @throws IllegalStateException 端口实现类型不符时抛出
     */
    public static Optional<AiGatewayPort> assembleGateway(
            Function<List<ModelProviderPort>, AiGatewayPort> gatewayFactory,
            PortBindingContext context,
            List<PortResolution> resolutions) {
        if (gatewayFactory == null) {
            throw new IllegalArgumentException("AI 网关工厂不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("端口绑定上下文不能为空");
        }
        if (resolutions == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        List<ModelProviderPort> providers = new ArrayList<>();
        for (PortResolution resolution : resolutions) {
            if (resolution == null || !ModelProviderPort.PORT_ID.equals(resolution.portId())) {
                continue;
            }
            Optional<Object> instance = context.supplyInstance(resolution.implementationId());
            if (instance.isEmpty()) {
                continue;
            }
            if (!(instance.get() instanceof ModelProviderPort provider)) {
                throw new IllegalStateException(
                        "模型供给端口的实现类型不符: " + resolution.implementationId()
                                + "（期望 " + ModelProviderPort.class.getSimpleName()
                                + "，实际 " + instance.get().getClass().getSimpleName() + "）");
            }
            providers.add(provider);
        }
        if (providers.isEmpty()) {
            // 未选中模型端口 —— 交回框架自带的厂商扩展，不做静默替换。
            return Optional.empty();
        }
        return Optional.of(gatewayFactory.apply(List.copyOf(providers)));
    }
}
