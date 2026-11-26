package io.github.itaudio.agentplatform.core.capability.sandbox;

import io.github.itaudio.agentplatform.spi.sandbox.SandboxBackend;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 沙箱后端注册表 —— 平台侧的<b>后端选择</b>逻辑。
 *
 * <p><b>后端选择来自部署配置，不来自智能体定义（R-T5-2 / 5.12）</b>：
 * 本注册表由<b>部署侧</b>填充可用后端；
 * 智能体定义与 {@code SandboxPolicy} 中均不出现具体后端标识。
 *
 * <p><b>不可用即装配期失败，不静默回退</b>（spec 要求）：
 * {@link #resolve(String)} 在找不到指定后端时抛
 * {@link IllegalStateException} 并指明后端不可用，
 * <b>不会</b>退回任意一个可用后端。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link SandboxBackend} 契约，
 * 不认任何具体的容器编排 / 集群客户端类型。
 */
public final class SandboxBackendRegistry {

    /** 后端标识 → 后端实现。 */
    private final Map<String, SandboxBackend> backends = new LinkedHashMap<>();

    /**
     * 注册一个沙箱后端。
     *
     * @param backend 后端实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 后端为 {@code null} 时抛出
     */
    public SandboxBackendRegistry register(SandboxBackend backend) {
        if (backend == null) {
            throw new IllegalArgumentException("沙箱后端不能为空");
        }
        backends.put(backend.id(), backend);
        return this;
    }

    /**
     * 解析指定标识的沙箱后端。
     *
     * @param backendId 后端标识；不可为空白
     * @return 后端实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 后端未注册或在当前环境不可用时抛出
     */
    public SandboxBackend resolve(String backendId) {
        if (backendId == null || backendId.isBlank()) {
            throw new IllegalArgumentException("沙箱后端标识不能为空");
        }
        SandboxBackend backend = backends.get(backendId);
        if (backend == null) {
            throw new IllegalStateException(
                    "配置的沙箱后端在当前环境不可用: " + backendId
                            + "，已注册的可用后端: " + backends.keySet()
                            + "（装配失败，不做静默回退）");
        }
        if (!backend.available()) {
            throw new IllegalStateException(
                    "配置的沙箱后端在当前环境不可用: " + backendId
                            + "（装配失败，不做静默回退）");
        }
        return backend;
    }

    /**
     * 查找指定标识的沙箱后端，不抛异常。
     *
     * @param backendId 后端标识；不可为空白
     * @return 后端实现；未注册或不可用时返回空
     */
    public Optional<SandboxBackend> find(String backendId) {
        if (backendId == null || backendId.isBlank()) {
            return Optional.empty();
        }
        SandboxBackend backend = backends.get(backendId);
        if (backend == null || !backend.available()) {
            return Optional.empty();
        }
        return Optional.of(backend);
    }

    /**
     * 返回全部已注册的后端标识。
     *
     * @return 后端标识集合
     */
    public java.util.Set<String> registeredBackendIds() {
        return java.util.Set.copyOf(backends.keySet());
    }
}
