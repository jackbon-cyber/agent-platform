package io.github.itaudio.agentplatform.core.capability.knowledge;

import io.github.itaudio.agentplatform.spi.knowledge.SemanticRetrievalExtension;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 语义检索扩展注册表 —— 部署侧登记可用的语义检索扩展。
 *
 * <p><b>与 {@link KnowledgeProviderRegistry} 的关系</b>：两者结构同构
 * （标识 → 实现、保持注册顺序、重复注册即拒绝），
 * 但服务于<b>不同的检索路径</b> ——
 * 前者是通用文档检索后端，后者是语义检索扩展。
 * 分成两个注册表而不是一个，是为了让「配了扩展却没配后端」
 * 这类错误在装配期被<b>分别</b>报出，而不是混成一团。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class SemanticRetrievalExtensionRegistry {

    /** 已登记的扩展：标识 → 实现。保持注册顺序。 */
    private final Map<String, SemanticRetrievalExtension> extensions = new LinkedHashMap<>();

    /**
     * 登记一个语义检索扩展。
     *
     * @param extension 扩展实现
     * @throws IllegalArgumentException 扩展为 {@code null}、标识为空白或标识重复时抛出
     */
    public void register(SemanticRetrievalExtension extension) {
        if (extension == null) {
            throw new IllegalArgumentException("语义检索扩展不能为空");
        }
        String extensionId = extension.id();
        if (extensionId == null || extensionId.isBlank()) {
            throw new IllegalArgumentException("语义检索扩展标识不能为空");
        }
        if (extensions.containsKey(extensionId)) {
            throw new IllegalArgumentException("语义检索扩展标识重复登记: " + extensionId);
        }
        extensions.put(extensionId, extension);
    }

    /**
     * 按标识查找扩展。
     *
     * @param extensionId 扩展标识
     * @return 扩展实现；未登记时返回 {@code null}
     */
    public SemanticRetrievalExtension find(String extensionId) {
        if (extensionId == null || extensionId.isBlank()) {
            return null;
        }
        return extensions.get(extensionId);
    }

    /**
     * 返回全部已登记的扩展标识。
     *
     * @return 扩展标识集合，按注册顺序
     */
    public java.util.Set<String> registeredIds() {
        return java.util.Set.copyOf(extensions.keySet());
    }

    /**
     * 返回已登记的扩展数量。
     *
     * @return 扩展数量
     */
    public int size() {
        return extensions.size();
    }
}
