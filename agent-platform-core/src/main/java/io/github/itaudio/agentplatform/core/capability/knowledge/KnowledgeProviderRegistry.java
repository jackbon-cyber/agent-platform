package io.github.itaudio.agentplatform.core.capability.knowledge;

import io.github.itaudio.agentplatform.spi.knowledge.KnowledgeProvider;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 知识检索后端注册表 —— 平台侧的<b>后端选择</b>逻辑。
 *
 * <p><b>后端选择来自部署配置，不来自智能体定义（R-T5-2 / 5.4）</b>：
 * 本注册表由<b>部署侧</b>填充可用后端；
 * 智能体定义与能力配置中除「后端名」外不出现任何技术栈细节，
 * 换后端时同一份定义无需修改。
 *
 * <p><b>不可用即装配期失败，不静默回退</b>（spec 要求）：
 * {@link #resolve(String)} 在找不到指定后端时抛
 * {@link IllegalStateException} 并指明后端不可用，
 * <b>不会</b>退回任意一个可用后端。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link KnowledgeProvider} 契约，
 * 不认任何具体的检索服务 SDK 类型。
 */
public final class KnowledgeProviderRegistry {

    /** 后端标识 → 后端实现。 */
    private final Map<String, KnowledgeProvider> providers = new LinkedHashMap<>();

    /**
     * 注册一个知识检索后端。
     *
     * @param provider 后端实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 后端为 {@code null} 时抛出
     */
    public KnowledgeProviderRegistry register(KnowledgeProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("知识检索后端不能为空");
        }
        providers.put(provider.id(), provider);
        return this;
    }

    /**
     * 解析指定标识的知识检索后端。
     *
     * @param providerId 后端标识；不可为空白
     * @return 后端实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 后端未注册或在当前环境不可用时抛出
     */
    public KnowledgeProvider resolve(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            throw new IllegalArgumentException("知识检索后端标识不能为空");
        }
        KnowledgeProvider provider = providers.get(providerId);
        if (provider == null) {
            throw new IllegalStateException(
                    "配置的知识检索后端在当前环境不可用: " + providerId
                            + "，已注册的可用后端: " + providers.keySet()
                            + "（装配失败，不做静默回退）");
        }
        if (!provider.available()) {
            throw new IllegalStateException(
                    "配置的知识检索后端在当前环境不可用: " + providerId
                            + "（装配失败，不做静默回退）");
        }
        return provider;
    }

    /**
     * 查找指定标识的知识检索后端，不抛异常。
     *
     * @param providerId 后端标识；不可为空白
     * @return 后端实现；未注册或不可用时返回空
     */
    public Optional<KnowledgeProvider> find(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return Optional.empty();
        }
        KnowledgeProvider provider = providers.get(providerId);
        if (provider == null || !provider.available()) {
            return Optional.empty();
        }
        return Optional.of(provider);
    }

    /**
     * 返回全部已注册的后端标识。
     *
     * @return 后端标识集合
     */
    public Set<String> registeredProviderIds() {
        return Set.copyOf(providers.keySet());
    }
}
