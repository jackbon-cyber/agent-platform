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
     * 部署级默认存储 —— 由端口绑定阶段写入。
     *
     * <p><b>为什么需要它</b>：
     * 能力配置 {@code memory.longterm.store} 的取值域是<b>封闭枚举</b>
     * （{@code PG_VECTOR} / {@code IN_MEMORY}），
     * 端口实现标识（{@code memory.semantic.pgvector}）<b>写不进去</b> ——
     * 解析期的语义校验会直接拒绝。
     *
     * <p>于是部署侧选了 pgvector 之后，正确的语义是
     * 「<b>部署级选定的存储成为中性槽位（{@code IN_MEMORY}）的实际所指</b>」：
     * 智能体定义里写的仍是 {@code store: IN_MEMORY}（中性表述），
     * 而运行期实际用的是部署侧选定的实现。
     *
     * <p><b>为空表示未接入端口绑定</b>：此时仍用构造注入的那个存储 ——
     * 既有行为完全不变。
     */
    private volatile LongTermStore deploymentDefault;

    /**
     * 登记<b>部署级默认存储</b> —— 端口绑定阶段写入。
     *
     * @param store 部署级默认存储；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public LongTermStoreRegistry registerDeploymentDefault(LongTermStore store) {
        if (store == null) {
            throw new IllegalArgumentException("部署级默认长期记忆存储不能为空");
        }
        this.deploymentDefault = store;
        return this;
    }

    /**
     * 返回部署级默认存储。
     *
     * @return 部署级默认存储；未接入端口绑定时返回空
     */
    public Optional<LongTermStore> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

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
