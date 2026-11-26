package io.github.itaudio.agentplatform.core.capability.skill;

import io.github.itaudio.agentplatform.spi.skill.SkillRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 技能来源注册表 —— 平台侧的<b>来源选择</b>逻辑。
 *
 * <p><b>来源选择来自部署配置，不来自智能体定义（R-T5-2 / 5.13）</b>：
 * 本注册表由<b>部署侧</b>填充可用来源；
 * 智能体定义与能力配置中除「来源名」外不出现任何技术栈细节，
 * 换来源时同一份定义无需修改。
 *
 * <p><b>不可用即装配期失败，不静默回退</b>（spec 要求）：
 * {@link #resolve(String)} 在找不到指定来源时抛
 * {@link IllegalStateException} 并指明来源不可用，
 * <b>不会</b>退回任意一个可用来源。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认 {@link SkillRepository} 契约，
 * 不认任何具体的 Git 客户端或 JDBC 驱动类型。
 */
public final class SkillRepositoryRegistry {

    /** 来源标识 → 来源实现。 */
    private final Map<String, SkillRepository> repositories = new LinkedHashMap<>();

    /**
     * 注册一个技能来源。
     *
     * @param repository 来源实现；不可为 {@code null}
     * @return 本注册表（便于链式调用）
     * @throws IllegalArgumentException 来源为 {@code null} 时抛出
     */
    public SkillRepositoryRegistry register(SkillRepository repository) {
        if (repository == null) {
            throw new IllegalArgumentException("技能来源不能为空");
        }
        repositories.put(repository.id(), repository);
        return this;
    }

    /**
     * 解析指定标识的技能来源。
     *
     * @param sourceId 来源标识；不可为空白
     * @return 来源实现
     * @throws IllegalArgumentException 标识为空白时抛出
     * @throws IllegalStateException 来源未注册或在当前环境不可用时抛出
     */
    public SkillRepository resolve(String sourceId) {
        if (sourceId == null || sourceId.isBlank()) {
            throw new IllegalArgumentException("技能来源标识不能为空");
        }
        SkillRepository repository = repositories.get(sourceId);
        if (repository == null) {
            throw new IllegalStateException(
                    "配置的技能来源在当前环境不可用: " + sourceId
                            + "，已注册的可用来源: " + repositories.keySet()
                            + "（装配失败，不做静默回退）");
        }
        return repository;
    }

    /**
     * 查找指定标识的技能来源，不抛异常。
     *
     * @param sourceId 来源标识；不可为空白
     * @return 来源实现；未注册时返回空
     */
    public Optional<SkillRepository> find(String sourceId) {
        if (sourceId == null || sourceId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(repositories.get(sourceId));
    }

    /**
     * 返回全部已注册的来源标识。
     *
     * @return 来源标识集合
     */
    public Set<String> registeredSourceIds() {
        return Set.copyOf(repositories.keySet());
    }
}
