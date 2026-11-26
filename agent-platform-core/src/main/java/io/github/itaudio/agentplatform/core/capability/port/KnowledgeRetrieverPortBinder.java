package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.knowledge.KnowledgeProviderRegistry;
import io.github.itaudio.agentplatform.core.capability.knowledge.RagCapability;
import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeRetrieverPort;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 知识检索端口的绑定器 —— 把 {@code knowledge.retriever} 端口接到
 * {@code RagCapability} 的知识检索后端注册表。
 *
 * <p><b>绑定后的标识</b>：{@code port:<端口实现标识>}，
 * 例如 {@code port:knowledge.retriever.pgvector}。
 * 用前缀而不是裸标识，是为了让「这个后端来自端口桥接」
 * 与「这个后端是能力侧原生实现」在标识上就能区分 ——
 * 两者的可用性判定与降级语义不同，不该混为一谈。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class KnowledgeRetrieverPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "知识检索后端注册表";

    @Override
    public String portId() {
        return KnowledgeRetrieverPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(KnowledgeRetrieverPort.PORT_ID);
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
        Optional<KnowledgeProviderRegistry> registry = context.registry(KnowledgeProviderRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            // 之所以不报错：能力侧是否装配 RagCapability 由定义决定，
            // 端口却是部署级的全局选择。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof KnowledgeRetrieverPort retriever)) {
            throw new IllegalStateException(
                    "知识检索端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + KnowledgeRetrieverPort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        KnowledgeProviderRegistry target = registry.get();
        // 登记为<b>部署级默认后端</b>，而不是又一个普通后端 ——
        // 能力配置 provider 的取值域是封闭枚举，
        // 端口实现标识写不进那个枚举；
        // 因此它必须占据 default 这个中性槽位，
        // 让「部署配置选了 pgvector」在运行期真的生效。
        target.registerDeploymentDefault(
                new RetrieverPortKnowledgeProvider(retriever, resolution.implementationId()));
        return Optional.of(PortBindingResult.of(
                resolution, RagCapability.CAPABILITY_ID, BINDING_TARGET));
    }
}
