package io.github.itaudio.agentplatform.core.capability.memory;

import io.github.itaudio.agentplatform.spi.memory.LongTermStore;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 长期记忆存储注册表 —— 平台侧的<b>存储选择</b>逻辑。
 *
 * <p><b>存储选择来自部署配置，不来自智能体定义（R-T5-2 同源原则）</b>：
 * 本注册表由<b>部署侧</b>填充可用存储；
 * 智能体定义与能力配置中除「存储名」外不出现任何技术栈细节，
 * 换存储时同一份定义无需修改。
 *
 * <p><b>与 {@code KnowledgeProviderRegistry} 同构</b>：
 * 后端选择与存储选择都是「装配期按配置解析一个已注册的契约实现」，
 * 两者的错误语义也一致 ——
 * <b>不可用即装配期失败，不静默回退</b>。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link LongTermStore} 契约，
 * 不认任何具体的存储 SDK 类型。
 */
public final class LongTermStoreRegistry {

    /** 存储标识 → 存储实现。 */
    private final Map<String, LongTermStore> stores = new LinkedHashMap<>();

    /**
     * 以指定标识注册一个长期记忆存储。
     *
     * <p><b>为什么必须显式给标识</b>：{@link LongTermStore} 契约<b>没有</b>
     * {@code id()} 方法 —— 存储实现不必自报身份，
     * 标识由部署侧在注册时给出。
     * 配置键 {@code store} 的取值（如 {@code PG_VECTOR}）正是这个标识。
     *
     * @param storeId 存储标识；不可为空白
     * @param store   存储实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public LongTermStoreRegistry register(String storeId, LongTermStore store) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("长期记忆存储标识不能为空");
        }
        if (store == null) {
            throw new IllegalArgumentException("长期记忆存储不能为空");
        }
        stores.put(storeId, store);
        return this;
    }

    /**
     * 解析指定标识的长期记忆存储。
     *
     * @param storeId 存储标识；不可为空白
     * @return 存储实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 存储未注册时抛出
     */
    public LongTermStore resolve(String storeId) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("长期记忆存储标识不能为空");
        }
        LongTermStore store = stores.get(storeId);
        if (store == null) {
            throw new IllegalStateException(
                    "配置的长期记忆存储在当前环境不可用: " + storeId
                            + "，已注册的可用存储: " + stores.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return store;
    }

    /**
     * 查找指定标识的长期记忆存储，不抛异常。
     *
     * @param storeId 存储标识；不可为空白
     * @return 存储实现；未注册时返回空
     */
    public Optional<LongTermStore> find(String storeId) {
        if (storeId == null || storeId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(stores.get(storeId));
    }

    /**
     * 返回全部已注册的存储标识。
     *
     * @return 存储标识集合
     */
    public Set<String> registeredStoreIds() {
        return Set.copyOf(stores.keySet());
    }
}
