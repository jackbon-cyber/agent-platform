package io.github.itaudio.agentplatform.core.capability.mindstate;

import io.github.itaudio.agentplatform.spi.mindstate.ProvenancePort;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 溯源注册表 —— 平台侧的<b>溯源存储选择</b>逻辑。
 *
 * <p><b>与心智状态注册表同构</b>：
 * 两者都是「装配期按配置解析一个已注册的契约实现」，
 * 错误语义也一致 ——
 * <b>不可用即装配期失败，不静默回退</b>。
 *
 * <p><b>为什么溯源单独成表而不并进心智状态注册表</b>：
 * 两者的<b>生命周期与故障域不同</b> ——
 * 心智状态是「判断」，溯源是「判断的依据」；
 * 溯源写入失败不应让心智状态的读写一起不可用。
 * 把它们分开，两个能力侧落点各自可独立降级。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link ProvenancePort} 契约，
 * 不认任何具体的存储 SDK 类型。
 */
public final class ProvenanceRegistry {

    /** 存储标识 → 存储实现。 */
    private final Map<String, ProvenancePort> stores = new LinkedHashMap<>();

    /** 部署级默认存储 —— 由端口绑定阶段写入。 */
    private volatile ProvenancePort deploymentDefault;

    /**
     * 登记<b>部署级默认存储</b> —— 端口绑定阶段写入。
     *
     * @param store 部署级默认存储；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public ProvenanceRegistry registerDeploymentDefault(ProvenancePort store) {
        if (store == null) {
            throw new IllegalArgumentException("部署级默认溯源存储不能为空");
        }
        this.deploymentDefault = store;
        return this;
    }

    /**
     * 返回部署级默认存储。
     *
     * @return 部署级默认存储；未接入端口绑定时返回空
     */
    public Optional<ProvenancePort> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 以指定标识注册一个溯源存储。
     *
     * @param storeId 存储标识；不可为空白
     * @param store   存储实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public ProvenanceRegistry register(String storeId, ProvenancePort store) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("溯源存储标识不能为空");
        }
        if (store == null) {
            throw new IllegalArgumentException("溯源存储不能为空");
        }
        stores.put(storeId, store);
        return this;
    }

    /**
     * 解析指定标识的溯源存储。
     *
     * @param storeId 存储标识；不可为空白
     * @return 存储实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 存储未注册时抛出
     */
    public ProvenancePort resolve(String storeId) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("溯源存储标识不能为空");
        }
        ProvenancePort store = stores.get(storeId);
        if (store == null) {
            throw new IllegalStateException(
                    "配置的溯源存储在当前环境不可用: " + storeId
                            + "，已注册的可用存储: " + stores.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return store;
    }

    /**
     * 查找指定标识的溯源存储，不抛异常。
     *
     * @param storeId 存储标识；不可为 {@code null}
     * @return 存储实现；未注册时返回空
     */
    public Optional<ProvenancePort> find(String storeId) {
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
