package io.github.itaudio.agentplatform.adapter.memory.memory;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.memory.MemoryRecord;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;
import io.github.itaudio.agentplatform.spi.memory.SemanticMemoryStorePort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 内存语义记忆适配器 —— 语义记忆存储端口的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「开发用的玩具」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 外部向量记忆服务不可用时，服务仍能存取语义记忆，代价是记忆不跨进程保留。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}，
 * 并且<b>不声明</b>向量维度 ——
 * 本实现用的是词法匹配而非向量索引，谎报维度会让装配期的维度校验
 * 通过却与运行期行为相反。
 *
 * <p><b>为什么复用 {@link io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore}</b>：
 * 语义记忆与通用长期记忆的存取语义完全一致（见
 * {@link SemanticMemoryStorePort} 的类级说明），
 * 本实现因此<b>委托</b>而非重写一遍存取逻辑 ——
 * 重写会让两处的作用域过滤与归并语义各自漂移，
 * 而作用域过滤是安全边界，漂移的代价是越权。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class InMemorySemanticMemoryAdapter implements SemanticMemoryStorePort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MEMORY_SEMANTIC_IN_MEMORY;

    /** 端口标识。 */
    public static final String PORT_ID = SemanticMemoryStorePort.PORT_ID;

    /** 被委托的通用长期记忆存储 —— 存取语义由它承担。 */
    private final io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore delegate;

    /**
     * 创建内存语义记忆适配器。
     *
     * @param scopeResolver 作用域解析器；不可为 {@code null}
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public InMemorySemanticMemoryAdapter(ScopeResolver scopeResolver) {
        if (scopeResolver == null) {
            throw new IllegalArgumentException("作用域解析器不能为空");
        }
        this.delegate = new io.github.itaudio.agentplatform.spi.memory.InMemoryLongTermStore(scopeResolver);
    }

    @Override
    public MemoryRecord remember(String content) {
        return delegate.remember(content);
    }

    @Override
    public MemoryRecord remember(String content, double weight) {
        return delegate.remember(content, weight);
    }

    @Override
    public List<MemoryRecord> search(String query, int topK) {
        return delegate.search(query, topK);
    }

    @Override
    public Optional<MemoryRecord> find(String id) {
        return delegate.find(id);
    }

    @Override
    public boolean forget(String id) {
        return delegate.forget(id);
    }

    @Override
    public List<MemoryRecord> archived(int topK) {
        return delegate.archived(topK);
    }

    @Override
    public Optional<MemoryRecord> consolidate(List<String> ids) {
        return delegate.consolidate(ids);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                SUPPORTS_CONSOLIDATION, "true",
                SUPPORTS_DECAY, "true",
                DEGRADED, "true"));
    }
}
