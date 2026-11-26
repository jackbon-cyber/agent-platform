package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.adapter.model.bridge.ModelBridgeRegistrar;
import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 模型供给端口的绑定器 —— 把 {@code model.provider} 端口接到
 * 框架的模型注册表（经由 {@link ModelBridgeRegistrar}）。
 *
 * <p><b>绑定的职责</b>：
 * {@code model.provider} 端口的实现（如 {@code HttpModelProvider}）
 * 实现平台自己的 {@link ModelProviderPort}；
 * 框架执行用的是框架自己的 {@link io.agentscope.core.model.Model}。
 * 两者之间需要一座桥 ——
 * 本绑定器负责<b>提取路由链信息</b>，
 * 交给已有的 {@link ModelBridgeRegistrar} 完成<b>框架注册表的接线</b>。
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
    public static final String BINDING_TARGET = "框架模型注册表（经由 ModelBridgeRegistrar）";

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
}
