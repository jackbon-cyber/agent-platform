package io.github.itaudio.agentplatform.adapter.memory.mem0;

import io.github.itaudio.agentplatform.spi.memory.Episode;
import io.github.itaudio.agentplatform.spi.memory.EpisodicStore;
import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * mem0 情景记忆适配器 —— 5.3 的默认适配器。
 *
 * <p><b>为什么走 HTTP 而不是 SDK</b>：mem0 的官方 SDK 依赖树庞大，
 * 内网 Maven 镜像拉不全；而 HTTP 接口是 mem0 真实对外暴露的服务契约。
 * 用 HTTP 既有真实的请求/响应模型、认证头与错误映射，
 * 又不把庞大的 SDK 拖进构建。
 *
 * <p><b>为什么在 adapter 层</b>（R-T5-2）：mem0 是<b>外部记忆框架</b>，
 * 属于技术栈实现；core 只承载平台语义（衰减与归并）。
 * 依赖方向 core ← adapter，单向。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：本实现把当前作用域
 * （{@code tenantId} / {@code ownerKey}）写进<b>请求体的过滤字段</b>，
 * 而不是在响应回来之后过滤 ——
 * 过滤发生在服务端，本地连别的主体的数据都收不到。
 *
 * <p><b>不做衰减、不做归并（R-T5-3）</b>：本实现只负责存取与原始权重。
 */
public final class Mem0EpisodicStore implements EpisodicStore {

    /** mem0 客户端。 */
    private final Mem0Client client;

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 时钟 —— 决定情景的发生时间。 */
    private final Clock clock;

    /**
     * 创建 mem0 情景记忆适配器。
     *
     * @param client         mem0 客户端；不可为 {@code null}
     * @param scopeResolver  作用域解析器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public Mem0EpisodicStore(Mem0Client client, ScopeResolver scopeResolver) {
        this(client, scopeResolver, Clock.systemUTC());
    }

    /**
     * 创建 mem0 情景记忆适配器。
     *
     * @param client         mem0 客户端；不可为 {@code null}
     * @param scopeResolver  作用域解析器；不可为 {@code null}
     * @param clock          时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public Mem0EpisodicStore(Mem0Client client, ScopeResolver scopeResolver, Clock clock) {
        if (client == null) {
            throw new IllegalArgumentException("mem0 客户端不能为空");
        }
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.client = client;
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
        String id = UUID.randomUUID().toString();
        Instant createdAt = Instant.now(clock);

        Mem0Client.AddRequest request = new Mem0Client.AddRequest(
                id,
                content,
                scope.tenantId(),
                scope.ownerKey(),
                weight,
                createdAt);
        client.add(request);

        return new Episode(
                id, scope.tenantId(), scope.ownerKey(), content, weight, createdAt, false);
    }

    @Override
    public List<Episode> recall(String query, int topK) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("检索词不能为空");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();

        // 作用域进请求 —— 过滤发生在 mem0 服务端（R-T5-1）。
        List<Mem0Client.MemoryEntry> entries =
                client.search(query, topK, scope.tenantId(), scope.ownerKey());

        List<Episode> episodes = new ArrayList<>();
        for (Mem0Client.MemoryEntry entry : entries) {
            // 服务端已按作用域过滤；本地再核一遍 —— 纵深防御，
            // 避免服务端配置失误导致越权数据进入本地。
            if (!scope.tenantId().equals(entry.tenantId())
                    || !scope.ownerKey().equals(entry.ownerKey())) {
                continue;
            }
            episodes.add(new Episode(
                    entry.id(),
                    entry.tenantId(),
                    entry.ownerKey(),
                    entry.content(),
                    entry.weight(),
                    entry.createdAt(),
                    entry.archived()));
        }
        return List.copyOf(episodes);
    }

    @Override
    public List<Episode> all() {
        MemoryScope scope = scopeResolver.currentScope();
        List<Mem0Client.MemoryEntry> entries =
                client.list(scope.tenantId(), scope.ownerKey());
        List<Episode> active = new ArrayList<>();
        for (Mem0Client.MemoryEntry entry : entries) {
            if (!scope.tenantId().equals(entry.tenantId())
                    || !scope.ownerKey().equals(entry.ownerKey())) {
                continue;
            }
            if (!entry.archived()) {
                active.add(new Episode(
                        entry.id(),
                        entry.tenantId(),
                        entry.ownerKey(),
                        entry.content(),
                        entry.weight(),
                        entry.createdAt(),
                        false));
            }
        }
        return List.copyOf(active);
    }

    @Override
    public List<Episode> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        MemoryScope scope = scopeResolver.currentScope();

        // 归档查询同样强制带作用域条件（R-T5-1）——
        // 归档是可追溯的数据，不是可以跨主体读取的旁路。
        //
        // 条数上限优先下推到服务端：mem0 的列表接口支持 limit，
        // 能少拉就别拉全量；本地再截一次是兜底 ——
        // 服务端若忽略 limit（实现方有权如此），契约仍成立。
        List<Mem0Client.MemoryEntry> entries =
                client.list(scope.tenantId(), scope.ownerKey(), topK);
        List<Episode> archived = new ArrayList<>();
        for (Mem0Client.MemoryEntry entry : entries) {
            if (!scope.tenantId().equals(entry.tenantId())
                    || !scope.ownerKey().equals(entry.ownerKey())) {
                continue;
            }
            if (!entry.archived()) {
                continue;
            }
            archived.add(new Episode(
                    entry.id(),
                    entry.tenantId(),
                    entry.ownerKey(),
                    entry.content(),
                    entry.weight(),
                    entry.createdAt(),
                    true));
        }
        // 按发生时间降序 —— 与其余实现的归档排序一致（最近的在前）。
        archived.sort((left, right) -> right.createdAt().compareTo(left.createdAt()));
        return List.copyOf(archived.subList(0, Math.min(topK, archived.size())));
    }

    @Override
    public boolean archive(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        MemoryScope scope = scopeResolver.currentScope();
        return client.archive(id.trim(), scope.tenantId(), scope.ownerKey());
    }

    /**
     * mem0 客户端 —— HTTP 适配层的出口。
     *
     * <p><b>为什么抽成接口</b>：HTTP 细节（URL、认证头、错误映射）
     * 全部收敛在这个接口之后；
     * {@link Mem0EpisodicStore} 因此不出现任何 HTTP 类型，
     * 测试也不必真的起一个 HTTP 服务。
     *
     * <p>生产实现见 {@link Mem0HttpClient}。
     */
    public interface Mem0Client {

        /**
         * 写入一条情景。
         *
         * @param request 写入请求
         * @throws Mem0ClientException 写入失败时抛出
         */
        void add(AddRequest request);

        /**
         * 检索情景。
         *
         * @param query    检索词
         * @param topK     返回条数上限
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 命中的情景条目
         * @throws Mem0ClientException 检索失败时抛出
         */
        List<MemoryEntry> search(String query, int topK, String tenantId, String ownerKey);

        /**
         * 列出某作用域下的全部情景。
         *
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 情景条目列表
         * @throws Mem0ClientException 读取失败时抛出
         */
        List<MemoryEntry> list(String tenantId, String ownerKey);

        /**
         * 列出某作用域下的情景，条数上限为 {@code topK}。
         *
         * <p><b>为什么多一个带上限的重载</b>：归档查询需要「最近 N 条归档记录」，
         * 而 mem0 的列表接口本身支持 {@code limit} —— 能下推到服务端时
         * 就<b>不下推</b>等于把全量数据拉回本地再丢弃，
         * 数据量大时是纯浪费。
         *
         * <p>实现方<b>可以</b>忽略 {@code topK}（返回全量），
         * 但调用方仍会本地截断 —— 因此「不超过 {@code topK} 条」这条契约
         * 由调用方兜底保证，不依赖服务端行为。
         *
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @param topK     返回条数上限；必须为正整数
         * @return 情景条目列表
         * @throws Mem0ClientException 读取失败时抛出
         */
        List<MemoryEntry> list(String tenantId, String ownerKey, int topK);

        /**
         * 归档一条情景。
         *
         * @param id       情景标识
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 是否确实归档了一条
         * @throws Mem0ClientException 归档失败时抛出
         */
        boolean archive(String id, String tenantId, String ownerKey);

        /**
         * 写入请求 —— 对应 mem0 的 {@code POST /memories} 请求体。
         *
         * @param id        情景标识
         * @param content   情景内容
         * @param tenantId  租户标识
         * @param ownerKey  归属主体标识
         * @param weight    原始权重
         * @param createdAt 发生时间
         */
        record AddRequest(
                String id,
                String content,
                String tenantId,
                String ownerKey,
                double weight,
                Instant createdAt) {

            /**
             * 转成请求体的键值对 —— 供 HTTP 客户端序列化。
             *
             * @return 请求体
             */
            public Map<String, Object> toPayload() {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("id", id);
                payload.put("messages", List.of(Map.of("role", "user", "content", content)));
                payload.put("metadata", Map.of(
                        "tenant_id", tenantId,
                        "owner_key", ownerKey,
                        "weight", weight,
                        "created_at", createdAt.toString()));
                return payload;
            }
        }

        /**
         * 情景条目 —— 对应 mem0 响应中的记忆条目。
         *
         * @param id        情景标识
         * @param tenantId  租户标识
         * @param ownerKey  归属主体标识
         * @param content   情景内容
         * @param weight    原始权重
         * @param createdAt 发生时间
         * @param archived  是否已归档
         */
        record MemoryEntry(
                String id,
                String tenantId,
                String ownerKey,
                String content,
                double weight,
                Instant createdAt,
                boolean archived) {
        }
    }

    /**
     * mem0 客户端异常 —— 把远端失败映射为平台可识别的异常类型。
     *
     * <p><b>异常类型不含任何技术栈类型</b>：签名与消息只用 JDK 类型，
     * 原始异常作为 cause 保留。
     */
    public static final class Mem0ClientException extends RuntimeException {

        /**
         * 构造异常。
         *
         * @param message 失败原因
         * @param cause   原始异常；可为 {@code null}
         */
        public Mem0ClientException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
