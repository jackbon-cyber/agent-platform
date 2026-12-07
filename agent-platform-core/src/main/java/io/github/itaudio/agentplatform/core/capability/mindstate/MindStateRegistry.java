package io.github.itaudio.agentplatform.core.capability.mindstate;

import io.github.itaudio.agentplatform.spi.mindstate.MindStatePort;
import io.github.itaudio.agentplatform.spi.mindstate.MindStateRecord;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 心智状态存储注册表 —— 平台侧的<b>存储选择</b>逻辑。
 *
 * <p><b>与 {@code LongTermStoreRegistry} 同构</b>：
 * 后端选择与存储选择都是「装配期按配置解析一个已注册的契约实现」，
 * 两者的错误语义也一致 ——
 * <b>不可用即装配期失败，不静默回退</b>。
 *
 * <p><b>为什么标识由部署侧给出而不由实现自报</b>：
 * {@link MindStatePort} 契约<b>没有</b> {@code id()} 方法 ——
 * 端口实现不必自报身份，标识由部署侧在注册时给出。
 * 而端口实现标识（如 {@code memory.mindstate.pgvector}）
 * 恰好就是部署侧登记时使用的键 ——
 * 于是「配置里写的存储名」与「部署侧选定的实现」用<b>同一个标识空间</b>，
 * 不必像长期记忆那样再维护一张「中性槽位 → 实际实现」的映射。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link MindStatePort} 契约，
 * 不认任何具体的存储 SDK 类型。
 */
public final class MindStateRegistry {

    /** 存储标识 → 存储实现。 */
    private final Map<String, MindStatePort> stores = new LinkedHashMap<>();

    /**
     * 部署级默认存储 —— 由端口绑定阶段写入。
     *
     * <p><b>为什么需要它</b>：
     * 配置键 {@code memory.mindstate.store} 的取值直接写端口实现标识
     * （如 {@code memory.mindstate.pgvector}）——
     * 于是「配置指定 pgvector」与「部署侧选了 pgvector」说的是同一件事，
     * 不需要再区分「中性槽位」与「实际实现」。
     * 但当配置<b>未指定</b>存储时，
     * 应当用部署侧选定的那个 —— 也就是这里登记的部署级默认存储。
     *
     * <p><b>为空表示未接入端口绑定</b>：此时能力用构造注入的那个存储。
     */
    private volatile MindStatePort deploymentDefault;

    /**
     * 登记<b>部署级默认存储</b> —— 端口绑定阶段写入。
     *
     * @param store 部署级默认存储；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    public MindStateRegistry registerDeploymentDefault(MindStatePort store) {
        if (store == null) {
            throw new IllegalArgumentException("部署级默认心智状态存储不能为空");
        }
        this.deploymentDefault = store;
        return this;
    }

    /**
     * 返回部署级默认存储。
     *
     * @return 部署级默认存储；未接入端口绑定时返回空
     */
    public Optional<MindStatePort> deploymentDefault() {
        return Optional.ofNullable(deploymentDefault);
    }

    /**
     * 以指定标识注册一个心智状态存储。
     *
     * @param storeId 存储标识；不可为空白
     * @param store   存储实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public MindStateRegistry register(String storeId, MindStatePort store) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("心智状态存储标识不能为空");
        }
        if (store == null) {
            throw new IllegalArgumentException("心智状态存储不能为空");
        }
        stores.put(storeId, store);
        return this;
    }

    /**
     * 解析指定标识的心智状态存储。
     *
     * @param storeId 存储标识；不可为空白
     * @return 存储实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 存储未注册时抛出
     */
    public MindStatePort resolve(String storeId) {
        if (storeId == null || storeId.isBlank()) {
            throw new IllegalArgumentException("心智状态存储标识不能为空");
        }
        MindStatePort store = stores.get(storeId);
        if (store == null) {
            throw new IllegalStateException(
                    "配置的心智状态存储在当前环境不可用: " + storeId
                            + "，已注册的可用存储: " + stores.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return store;
    }

    /**
     * 查找指定标识的心智状态存储，不抛异常。
     *
     * @param storeId 存储标识；不可为 {@code null}
     * @return 存储实现；未注册时返回空
     */
    public Optional<MindStatePort> find(String storeId) {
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
