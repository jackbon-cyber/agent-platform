package io.github.itaudio.agentplatform.spi.memory;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内存态的长期记忆存储 —— 长期记忆契约的<b>参考实现</b>。
 *
 * <p><b>为什么放在 SPI 层</b>：与 {@link io.github.itaudio.agentplatform.spi.capability.InMemoryTaskMemoryStore}
 * 同理 —— 契约在 SPI，实现也在 SPI，才能被 core 与 adapter 两侧共享同一份语义。
 *
 * <p><b>作用域过滤的实现方式</b>：本实现把记录按作用域分组存放，
 * 检索时<b>只取当前作用域那一份</b> ——
 * 这不是「过滤」，而是「根本拿不到别的作用域的容器」。
 * 换言之，越权在结构上不可能发生，而不是靠一条 WHERE 子句拦住。
 *
 * <p><b>与 PostgreSQL 实现的差异</b>：本实现按作用域分容器，
 * 而 PostgreSQL 实现靠 {@code WHERE owner_key = ? AND tenant_id = ?} 强制过滤。
 * 二者对外契约语义<b>完全一致</b>，差异只在实现机制。
 */
public final class InMemoryLongTermStore implements LongTermStore {

    /** 作用域 → 该作用域下的记录（按写入顺序）。 */
    private final Map<MemoryScope, Map<String, MemoryRecord>> records = new ConcurrentHashMap<>();

    /** 作用域 → 该作用域下已归档（软删除）的记录。 */
    private final Map<MemoryScope, Map<String, MemoryRecord>> archivedRecords = new ConcurrentHashMap<>();

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 时钟 —— 决定记录的创建时间。 */
    private final Clock clock;

    /**
     * 以默认时钟创建。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     */
    public InMemoryLongTermStore(ScopeResolver scopeResolver) {
        this(scopeResolver, Clock.systemUTC());
    }

    /**
     * 创建内存态长期记忆存储。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     * @param clock         时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public InMemoryLongTermStore(ScopeResolver scopeResolver, Clock clock) {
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
    public MemoryRecord remember(String content) {
        return remember(content, 1.0d);
    }

    @Override
    public MemoryRecord remember(String content, double weight) {
        if (content == null) {
            throw new IllegalArgumentException("记忆内容不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        MemoryRecord record = new MemoryRecord(
                UUID.randomUUID().toString(),
                scope.tenantId(),
                scope.ownerKey(),
                content,
                weight,
                Instant.now(clock));
        records.computeIfAbsent(scope, ignored -> new LinkedHashMap<>()).put(record.id(), record);
        return record;
    }

    @Override
    public List<MemoryRecord> search(String query, int topK) {
        String normalizedQuery = requireQuery(query);
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        // 只取当前作用域那一份容器 —— 别的作用域的记录根本不在手边。
        Map<String, MemoryRecord> scoped = records.get(scopeResolver.currentScope());
        if (scoped == null) {
            return List.of();
        }
        List<MemoryRecord> hits = new ArrayList<>();
        synchronized (scoped) {
            for (MemoryRecord record : scoped.values()) {
                if (matches(record.content(), normalizedQuery)) {
                    hits.add(record);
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
    public Optional<MemoryRecord> find(String id) {
        String normalizedId = requireId(id);
        Map<String, MemoryRecord> scoped = records.get(scopeResolver.currentScope());
        if (scoped == null) {
            return Optional.empty();
        }
        synchronized (scoped) {
            return Optional.ofNullable(scoped.get(normalizedId));
        }
    }

    @Override
    public boolean forget(String id) {
        String normalizedId = requireId(id);
        Map<String, MemoryRecord> scoped = records.get(scopeResolver.currentScope());
        if (scoped == null) {
            return false;
        }
        synchronized (scoped) {
            MemoryRecord record = scoped.remove(normalizedId);
            if (record == null) {
                return false;
            }
            // 软删除：记录移入归档区，内容可追溯 —— 与 PgVector 实现的 forgotten 标记语义一致。
            archivedRecords
                    .computeIfAbsent(scopeResolver.currentScope(), ignored -> new LinkedHashMap<>())
                    .put(normalizedId, record);
            return true;
        }
    }

    @Override
    public Optional<MemoryRecord> consolidate(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("待归并的记录标识不可为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        Map<String, MemoryRecord> scoped = records.get(scope);
        if (scoped == null) {
            return Optional.empty();
        }
        List<MemoryRecord> merged = new ArrayList<>();
        synchronized (scoped) {
            for (String id : ids) {
                String normalizedId = requireId(id);
                MemoryRecord record = scoped.get(normalizedId);
                if (record != null) {
                    merged.add(record);
                }
            }
        }
        if (merged.isEmpty()) {
            return Optional.empty();
        }

        // 归并：保留全部原始内容，逐条拼接 —— 信息不丢（R-T5-3）。
        StringBuilder content = new StringBuilder();
        double weight = 0.0d;
        for (MemoryRecord record : merged) {
            if (content.length() > 0) {
                content.append('\n');
            }
            content.append(record.content());
            weight = Math.max(weight, record.weight());
        }
        MemoryRecord consolidated = new MemoryRecord(
                UUID.randomUUID().toString(),
                scope.tenantId(),
                scope.ownerKey(),
                content.toString(),
                weight,
                Instant.now(clock));
        synchronized (scoped) {
            scoped.put(consolidated.id(), consolidated);
            // 原始记录退出活跃召回集，但移入归档区 —— 内容可追溯，
            // 与 PgVector 实现的 forgotten 软删除语义一致。
            Map<String, MemoryRecord> archive =
                    archivedRecords.computeIfAbsent(scope, ignored -> new LinkedHashMap<>());
            for (MemoryRecord record : merged) {
                scoped.remove(record.id());
                archive.put(record.id(), record);
            }
        }
        return Optional.of(consolidated);
    }

    @Override
    public List<MemoryRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        Map<String, MemoryRecord> archive = archivedRecords.get(scopeResolver.currentScope());
        if (archive == null) {
            return List.of();
        }
        List<MemoryRecord> archived;
        synchronized (archive) {
            archived = new ArrayList<>(archive.values());
        }
        archived.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return List.copyOf(archived.subList(0, Math.min(topK, archived.size())));
    }

    /**
     * 返回已归档的长期记忆记录 —— 供审计与追溯使用。
     *
     * <p>这是<b>存储层的辅助查询</b>，不参与活跃检索；
     * 它存在的意义是证明「遗忘与归并不等于物理删除」——
     * 语义与 PgVector 实现的 {@code forgotten = TRUE} 软删除一致。
     *
     * <p><b>契约入口是 {@link #archived(int)}</b>：本方法返回全部归档记录，
     * 便于调试与审计；面向契约编程的调用方请用 {@link #archived(int)}。
     *
     * @return 当前作用域下已归档的记录列表
     */
    public List<MemoryRecord> archivedRecords() {
        Map<String, MemoryRecord> archive = archivedRecords.get(scopeResolver.currentScope());
        if (archive == null) {
            return List.of();
        }
        synchronized (archive) {
            return List.copyOf(archive.values());
        }
    }

    /**
     * 判断内容是否命中检索词。
     *
     * <p>本实现用<b>大小写不敏感的子串匹配</b>作为相关度判据 ——
     * 它足够表达「命中 / 不命中」的契约语义，不试图模拟向量检索的排序。
     * 真正的向量检索由 PostgreSQL + pgvector 实现承担。
     *
     * @param content 记忆内容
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
