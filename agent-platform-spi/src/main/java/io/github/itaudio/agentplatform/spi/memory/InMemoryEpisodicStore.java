package io.github.itaudio.agentplatform.spi.memory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存态的情景记忆存储 —— 情景记忆契约的<b>参考实现</b>。
 *
 * <p><b>作用域过滤</b>：与 {@link InMemoryLongTermStore} 同理 ——
 * 记录按作用域分组存放，召回时只取当前作用域那一份容器。
 *
 * <p><b>不做衰减、不做归并（R-T5-3）</b>：本实现只负责存取与保留<b>原始权重</b>。
 * 衰减与归并是 core 的平台策略，作用于本实现返回的记录。
 * 换言之：把一条一周前的情景原样召回出来是本实现的<b>正确行为</b> ——
 * 衰减由策略层在召回之后施加。
 */
public final class InMemoryEpisodicStore implements EpisodicStore {

    /** 作用域 → 该作用域下的情景（按写入顺序）。 */
    private final Map<MemoryScope, Map<String, Episode>> episodes = new ConcurrentHashMap<>();

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 时钟 —— 决定情景的发生时间。 */
    private final Clock clock;

    /**
     * 以默认时钟创建。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     */
    public InMemoryEpisodicStore(ScopeResolver scopeResolver) {
        this(scopeResolver, Clock.systemUTC());
    }

    /**
     * 创建内存态情景记忆存储。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     * @param clock         时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public InMemoryEpisodicStore(ScopeResolver scopeResolver, Clock clock) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.scopeResolver = scopeResolver;
        this.clock = clock;
    }

    @Override
    public Episode append(String content) {
        return append(content, 1.0d);
    }

    @Override
    public Episode append(String content, double weight) {
        if (content == null) {
            throw new IllegalArgumentException("情景内容不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Episode episode = new Episode(
                UUID.randomUUID().toString(),
                scope.tenantId(),
                scope.ownerKey(),
                content,
                weight,
                Instant.now(clock),
                false);
        episodes.computeIfAbsent(scope, ignored -> new LinkedHashMap<>()).put(episode.id(), episode);
        return episode;
    }

    @Override
    public List<Episode> recall(String query, int topK) {
        String normalizedQuery = requireQuery(query);
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        Map<String, Episode> scoped = episodes.get(scopeResolver.currentScope());
        if (scoped == null) {
            return List.of();
        }
        List<Episode> hits = new ArrayList<>();
        synchronized (scoped) {
            for (Episode episode : scoped.values()) {
                // 已归档的情景退出活跃召回集，但内容仍保留在存储里可追溯。
                if (!episode.archived() && matches(episode.content(), normalizedQuery)) {
                    hits.add(episode);
                }
            }
        }
        hits.sort((left, right) -> {
            int byWeight = Double.compare(right.weight(), left.weight());
            if (byWeight != 0) {
                return byWeight;
            }
            return left.createdAt().compareTo(right.createdAt());
        });
        return List.copyOf(hits.subList(0, Math.min(topK, hits.size())));
    }

    @Override
    public List<Episode> all() {
        Map<String, Episode> scoped = episodes.get(scopeResolver.currentScope());
        if (scoped == null) {
            return List.of();
        }
        List<Episode> active = new ArrayList<>();
        synchronized (scoped) {
            for (Episode episode : scoped.values()) {
                if (!episode.archived()) {
                    active.add(episode);
                }
            }
        }
        return List.copyOf(active);
    }

    @Override
    public boolean archive(String id) {
        String normalizedId = requireId(id);
        Map<String, Episode> scoped = episodes.get(scopeResolver.currentScope());
        if (scoped == null) {
            return false;
        }
        synchronized (scoped) {
            Episode episode = scoped.get(normalizedId);
            if (episode == null || episode.archived()) {
                return false;
            }
            // 归档 = 退出活跃召回集，但内容保留 —— 可追溯。
            scoped.put(
                    normalizedId,
                    new Episode(
                            episode.id(),
                            episode.tenantId(),
                            episode.ownerKey(),
                            episode.content(),
                            episode.weight(),
                            episode.createdAt(),
                            true));
            return true;
        }
    }

    @Override
    public List<Episode> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        Map<String, Episode> scoped = episodes.get(scopeResolver.currentScope());
        if (scoped == null) {
            return List.of();
        }
        List<Episode> archived = new ArrayList<>();
        synchronized (scoped) {
            for (Episode episode : scoped.values()) {
                if (episode.archived()) {
                    archived.add(episode);
                }
            }
        }
        archived.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return List.copyOf(archived.subList(0, Math.min(topK, archived.size())));
    }

    /**
     * 返回已归档的情景 —— 供审计与追溯使用。
     *
     * <p>这是<b>存储层的辅助查询</b>，不参与活跃召回；
     * 它存在的意义是证明「归档不等于删除」。
     *
     * <p><b>契约入口是 {@link #archived(int)}</b>：本方法返回全部归档情景，
     * 便于调试与审计；面向契约编程的调用方请用 {@link #archived(int)}。
     *
     * @return 当前作用域下已归档的情景列表
     */
    public List<Episode> archived() {
        Map<String, Episode> scoped = episodes.get(scopeResolver.currentScope());
        if (scoped == null) {
            return List.of();
        }
        List<Episode> archived = new ArrayList<>();
        synchronized (scoped) {
            for (Episode episode : scoped.values()) {
                if (episode.archived()) {
                    archived.add(episode);
                }
            }
        }
        return List.copyOf(archived);
    }

    /**
     * 判断内容是否命中检索词。
     *
     * <p>大小写不敏感的子串匹配 —— 足以表达「命中 / 不命中」的契约语义。
     *
     * @param content 情景内容
     * @param query   规范化后的检索词
     * @return 是否命中
     */
    private static boolean matches(String content, String query) {
        return content.toLowerCase(Locale.ROOT).contains(query);
    }

    private static String requireQuery(String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("检索词不能为空");
        }
        return query.trim().toLowerCase(Locale.ROOT);
    }

    private static String requireId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        return id.trim();
    }
}
