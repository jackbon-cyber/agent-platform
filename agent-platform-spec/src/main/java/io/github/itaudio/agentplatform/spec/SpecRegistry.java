package io.github.itaudio.agentplatform.spec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 智能体定义的注册表 —— 按名称与版本管理多版本定义。
 *
 * <p><b>多版本并存</b>：同一名称下可注册多个版本的定义，
 * 每个版本保有<b>各自独立</b>的定义内容 ——
 * 注册新版本不会覆盖旧版本，旧版本仍可查询。
 *
 * <p><b>版本号格式</b>：版本号必须符合语义化版本格式
 * （{@code MAJOR.MINOR.PATCH}，可带预发布后缀）——
 * 注册时校验，格式非法即拒绝，不静默接受。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class SpecRegistry {

    /** 名称 → 版本 → 定义。保持注册顺序，便于稳定列举。 */
    private final Map<String, Map<String, AgentSpec>> byName = new LinkedHashMap<>();

    /**
     * 注册一份定义。
     *
     * <p><b>重复注册</b>：同名称同版本重复注册时，
     * <b>后注册者覆盖先注册者</b>（同版本即同一实体的重新发布），
     * 并返回被覆盖的旧定义供调用方追溯。
     *
     * @param spec 智能体定义
     * @return 被覆盖的旧定义；无覆盖时返回空
     * @throws IllegalArgumentException 定义缺少名称、版本，或版本号不符合语义化版本格式时抛出
     */
    public Optional<AgentSpec> register(AgentSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("智能体定义不能为空");
        }
        Metadata metadata = spec.metadata();
        if (metadata == null || isBlank(metadata.name())) {
            throw new IllegalArgumentException("智能体定义缺少名称（metadata.name）");
        }
        if (isBlank(metadata.version())) {
            throw new IllegalArgumentException(
                    "智能体定义缺少版本（metadata.version）: " + metadata.name());
        }
        if (!SpecVersion.isSemanticVersion(metadata.version())) {
            throw new IllegalArgumentException(
                    "智能体定义的版本号必须符合语义化版本格式: " + metadata.version()
                            + "（期望形如 1.0.0）");
        }
        Map<String, AgentSpec> versions = byName.computeIfAbsent(
                metadata.name(), ignored -> new LinkedHashMap<>());
        return Optional.ofNullable(versions.put(metadata.version(), spec));
    }

    /**
     * 查询指定名称下的全部版本。
     *
     * @param name 智能体名称
     * @return 该名称下的全部定义，按注册顺序；名称不存在时返回空列表
     */
    public List<AgentSpec> versionsOf(String name) {
        if (isBlank(name)) {
            return List.of();
        }
        Map<String, AgentSpec> versions = byName.get(name);
        if (versions == null) {
            return List.of();
        }
        return List.copyOf(new ArrayList<>(versions.values()));
    }

    /**
     * 查询指定名称与版本的定义。
     *
     * @param name    智能体名称
     * @param version 版本号
     * @return 定义；不存在时返回空
     */
    public Optional<AgentSpec> find(String name, String version) {
        if (isBlank(name) || isBlank(version)) {
            return Optional.empty();
        }
        Map<String, AgentSpec> versions = byName.get(name);
        if (versions == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(versions.get(version));
    }

    /**
     * 查询全部已注册的名称。
     *
     * @return 名称列表，按注册顺序
     */
    public List<String> names() {
        return List.copyOf(byName.keySet());
    }

    /**
     * 返回已注册定义的总数。
     *
     * @return 定义总数
     */
    public int size() {
        int total = 0;
        for (Map<String, AgentSpec> versions : byName.values()) {
            total += versions.size();
        }
        return total;
    }

    /**
     * 判断字符串是否为 {@code null} 或空白。
     *
     * @param value 字符串
     * @return 是否为空白
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
