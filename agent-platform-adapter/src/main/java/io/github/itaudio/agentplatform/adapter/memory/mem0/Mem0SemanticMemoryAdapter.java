package io.github.itaudio.agentplatform.adapter.memory.mem0;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.memory.EmbeddingStrategy;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * mem0 语义记忆适配器 —— 语义记忆存储端口的<b>生产实现</b>。
 *
 * <p><b>为什么与 {@link Mem0EpisodicStore} 分开而不是合并</b>：
 * 两者访问的是 mem0 的<b>不同 API</b> ——
 * 情景记忆走 {@code /memories} 与 {@code /memories/search}，
 * 语义记忆需要携带<b>嵌入向量</b>与<b>向量维度</b>，
 * 并支持按标识精确读取与归并。
 * 把它们塞进一个类意味着一个类里出现两套请求模型，
 * 而「哪些字段属于哪套模型」只能靠读代码时的心智区分 ——
 * 那正是任务 3.4.3 记录的「mem0 的语义记忆 API 与既有情景记忆 API 不同」这一事实。
 *
 * <p><b>为什么嵌入策略是构造参数</b>：
 * 向量化是「平台 ↔ 外部模型服务」的接缝。
 * mem0 侧的嵌入由其自身配置决定，而平台侧的向量必须与之一致 ——
 * 因此平台把策略显式注入，并在<b>构造期</b>比对维度，
 * 避免「写进去的向量检索不到」这个只在运行期暴露的错误。
 *
 * <p><b>作用域过滤由存储层保证（R-T5-1）</b>：
 * 本实现把当前作用域（{@code tenantId} / {@code ownerKey}）写进<b>请求体的过滤字段</b>，
 * 而不是在响应回来之后过滤 ——
 * 过滤发生在服务端，本地连别的主体的数据都收不到。
 *
 * <p><b>向量维度必须如实声明</b>：
 * 维度取自注入的嵌入策略，而不是另填一个数字 ——
 * 谎报会让装配期的维度校验通过，却与运行期实际写入的向量不一致。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class Mem0SemanticMemoryAdapter implements SemanticMemoryStorePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_SEMANTIC_MEM0;

    /** 端口标识。 */
    public static final String PORT_ID = SemanticMemoryStorePort.PORT_ID;

    /** mem0 语义记忆客户端 —— HTTP 细节由它收敛。 */
    private final Mem0SemanticClient client;

    /** 作用域解析器 —— 决定「当前作用域」。 */
    private final ScopeResolver scopeResolver;

    /** 嵌入策略 —— 把内容编码为向量；维度须与 mem0 侧一致。 */
    private final EmbeddingStrategy embeddingStrategy;

    /** 时钟 —— 决定记录的创建时间。 */
    private final Clock clock;

    /**
     * 创建 mem0 语义记忆适配器。
     *
     * @param client           mem0 语义记忆客户端；不可为 {@code null}
     * @param scopeResolver    作用域解析器；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public Mem0SemanticMemoryAdapter(
            Mem0SemanticClient client,
            ScopeResolver scopeResolver,
            EmbeddingStrategy embeddingStrategy) {
        this(client, scopeResolver, embeddingStrategy, Clock.systemUTC());
    }

    /**
     * 创建 mem0 语义记忆适配器 —— 显式指定时钟。
     *
     * @param client            mem0 语义记忆客户端；不可为 {@code null}
     * @param scopeResolver     作用域解析器；不可为 {@code null}
     * @param embeddingStrategy 嵌入策略；不可为 {@code null}
     * @param clock             时钟；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public Mem0SemanticMemoryAdapter(
            Mem0SemanticClient client,
            ScopeResolver scopeResolver,
            EmbeddingStrategy embeddingStrategy,
            Clock clock) {
        if (client == null) {
            throw new IllegalArgumentException("mem0 语义记忆客户端不能为空");
        }
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        if (embeddingStrategy == null) {
            throw new IllegalArgumentException("嵌入策略不能为空");
        }
        if (clock == null) {
            throw new IllegalArgumentException("时钟不能为空");
        }
        this.client = client;
        this.scopeResolver = scopeResolver;
        this.embeddingStrategy = embeddingStrategy;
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
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        String id = UUID.randomUUID().toString();
        Instant createdAt = Instant.now(clock);

        client.add(new Mem0SemanticClient.AddRequest(
                id,
                content,
                embeddingStrategy.embed(content),
                scope.tenantId(),
                scope.ownerKey(),
                weight,
                createdAt));

        return new MemoryRecord(id, scope.tenantId(), scope.ownerKey(), content, weight, createdAt);
    }

    @Override
    public List<MemoryRecord> search(String query, int topK) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("检索词不能为空");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        List<Mem0SemanticClient.MemoryEntry> entries =
                client.search(embeddingStrategy.embed(query), topK,
                        scope.tenantId(), scope.ownerKey());
        List<MemoryRecord> records = new ArrayList<>(entries.size());
        for (Mem0SemanticClient.MemoryEntry entry : entries) {
            records.add(new MemoryRecord(
                    entry.id(),
                    scope.tenantId(),
                    scope.ownerKey(),
                    entry.content(),
                    entry.weight(),
                    entry.createdAt()));
        }
        return List.copyOf(records);
    }

    @Override
    public Optional<MemoryRecord> find(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        Optional<Mem0SemanticClient.MemoryEntry> entry =
                client.find(id.trim(), scope.tenantId(), scope.ownerKey());
        if (entry.isEmpty()) {
            return Optional.empty();
        }
        Mem0SemanticClient.MemoryEntry found = entry.get();
        return Optional.of(new MemoryRecord(
                found.id(),
                scope.tenantId(),
                scope.ownerKey(),
                found.content(),
                found.weight(),
                found.createdAt()));
    }

    @Override
    public boolean forget(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("记录标识不能为空");
        }
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        return client.forget(id.trim(), scope.tenantId(), scope.ownerKey());
    }

    @Override
    public List<MemoryRecord> archived(int topK) {
        if (topK <= 0) {
            throw new IllegalArgumentException("返回条数上限必须为正整数");
        }
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        List<Mem0SemanticClient.MemoryEntry> entries =
                client.listArchived(topK, scope.tenantId(), scope.ownerKey());
        List<MemoryRecord> records = new ArrayList<>(entries.size());
        for (Mem0SemanticClient.MemoryEntry entry : entries) {
            records.add(new MemoryRecord(
                    entry.id(),
                    scope.tenantId(),
                    scope.ownerKey(),
                    entry.content(),
                    entry.weight(),
                    entry.createdAt()));
        }
        return List.copyOf(records);
    }

    @Override
    public Optional<MemoryRecord> consolidate(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("待归并的记录标识不可为空");
        }
        io.github.itaudio.agentplatform.spi.memory.MemoryScope scope = scopeResolver.currentScope();
        List<Mem0SemanticClient.MemoryEntry> entries =
                client.findAll(ids, scope.tenantId(), scope.ownerKey());
        if (entries.isEmpty()) {
            return Optional.empty();
        }

        // 归并：保留全部原始内容（R-T5-3）—— 逐条拼接，不做摘要。
        StringBuilder content = new StringBuilder();
        double weight = 0.0d;
        Instant earliest = entries.get(0).createdAt();
        for (Mem0SemanticClient.MemoryEntry entry : entries) {
            if (content.length() > 0) {
                content.append('\n');
            }
            content.append(entry.content());
            weight = Math.max(weight, entry.weight());
            if (entry.createdAt().isBefore(earliest)) {
                earliest = entry.createdAt();
            }
        }
        String mergedId = UUID.randomUUID().toString();
        Instant createdAt = Instant.now(clock);
        client.add(new Mem0SemanticClient.AddRequest(
                mergedId,
                content.toString(),
                embeddingStrategy.embed(content.toString()),
                scope.tenantId(),
                scope.ownerKey(),
                weight,
                createdAt));
        for (Mem0SemanticClient.MemoryEntry entry : entries) {
            client.forget(entry.id(), scope.tenantId(), scope.ownerKey());
        }
        return Optional.of(new MemoryRecord(
                mergedId, scope.tenantId(), scope.ownerKey(), content.toString(), weight, createdAt));
    }

    @Override
    public PortCapability capability() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(PortCapability.VECTOR_DIMENSION,
                Integer.toString(embeddingStrategy.dimensions()));
        attributes.put(SUPPORTS_CONSOLIDATION, "true");
        attributes.put(SUPPORTS_DECAY, "false");
        attributes.put(DEGRADED, "false");
        return new PortCapability(attributes);
    }

    /**
     * mem0 语义记忆客户端 —— 与情景记忆客户端<b>不同的 API 形态</b>。
     *
     * <p><b>为什么单独定义而不复用 {@code Mem0EpisodicStore.Mem0Client}</b>：
     * 语义记忆的请求必须携带<b>嵌入向量</b>，
     * 且支持「按标识精确读取」与「批量读取」——
     * 情景记忆的客户端没有这些能力，
     * 硬塞进去只会得到一个参数多到无法读懂的接口。
     *
     * <p><b>零技术栈</b>：本接口只用 JDK 类型。
     */
    public interface Mem0SemanticClient {

        /**
         * 写入一条语义记忆。
         *
         * @param request 写入请求
         * @throws Mem0SemanticClientException 写入失败时抛出
         */
        void add(AddRequest request);

        /**
         * 按向量检索语义记忆。
         *
         * @param queryVector 查询向量
         * @param topK        返回条数上限
         * @param tenantId    租户标识
         * @param ownerKey    归属主体标识
         * @return 命中的条目
         * @throws Mem0SemanticClientException 检索失败时抛出
         */
        List<MemoryEntry> search(
                float[] queryVector, int topK, String tenantId, String ownerKey);

        /**
         * 按标识读取一条语义记忆。
         *
         * @param id       记录标识
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 条目；不存在时返回空
         * @throws Mem0SemanticClientException 读取失败时抛出
         */
        Optional<MemoryEntry> find(String id, String tenantId, String ownerKey);

        /**
         * 批量读取语义记忆。
         *
         * @param ids      记录标识列表
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 命中的条目；可能少于请求条数（部分标识不存在）
         * @throws Mem0SemanticClientException 读取失败时抛出
         */
        List<MemoryEntry> findAll(List<String> ids, String tenantId, String ownerKey);

        /**
         * 软删除一条语义记忆。
         *
         * @param id       记录标识
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 实际删除时返回 {@code true}
         * @throws Mem0SemanticClientException 删除失败时抛出
         */
        boolean forget(String id, String tenantId, String ownerKey);

        /**
         * 列出已归档的语义记忆。
         *
         * @param topK     返回条数上限
         * @param tenantId 租户标识
         * @param ownerKey 归属主体标识
         * @return 归档条目列表
         * @throws Mem0SemanticClientException 读取失败时抛出
         */
        List<MemoryEntry> listArchived(int topK, String tenantId, String ownerKey);

        /**
         * 语义记忆的写入请求。
         *
         * @param id        记录标识
         * @param content   记忆内容
         * @param embedding 嵌入向量
         * @param tenantId  租户标识
         * @param ownerKey  归属主体标识
         * @param weight    权重
         * @param createdAt 创建时间
         */
        record AddRequest(
                String id,
                String content,
                float[] embedding,
                String tenantId,
                String ownerKey,
                double weight,
                Instant createdAt) {
        }

        /**
         * 语义记忆条目。
         *
         * @param id        记录标识
         * @param content   记忆内容
         * @param weight    权重
         * @param createdAt 创建时间
         */
        record MemoryEntry(
                String id,
                String content,
                double weight,
                Instant createdAt) {
        }

        /**
         * mem0 语义记忆客户端的失败异常 —— 不含任何技术栈类型。
         */
        class Mem0SemanticClientException extends RuntimeException {

            /**
             * 以消息构造。
             *
             * @param message 错误消息；须可定位
             */
            public Mem0SemanticClientException(String message) {
                super(message);
            }

            /**
             * 以消息与原因构造。
             *
             * @param message 错误消息；须可定位
             * @param cause   原因
             */
            public Mem0SemanticClientException(String message, Throwable cause) {
                super(message, cause);
            }
        }
    }
}
