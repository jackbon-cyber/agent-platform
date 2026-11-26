package io.github.itaudio.agentplatform.e2e;

import io.github.itaudio.agentplatform.spi.memory.MemoryScope;
import io.github.itaudio.agentplatform.spi.memory.ScopeResolver;

/**
 * 端到端验证的记忆作用域解析器 —— 部署侧的固定作用域。
 *
 * <p><b>为什么需要它</b>：
 * 长期记忆与情景记忆的存储（{@code InMemoryLongTermStore} /
 * {@code InMemoryEpisodicStore}）都按<b>作用域</b>隔离读写 ——
 * 租户维度 + 归属主体维度。
 * 作用域由<b>部署侧</b>提供（请求上下文绑定当前租户与主体），
 * 端到端验证需要一个确定的相同作用域，否则记忆读写无从下手。
 *
 * <p><b>为什么是单例</b>：作用域在整个验证进程内是固定的 ——
 * 这让「同一份定义装配两次」的幂等性断言不受作用域漂移影响。
 */
enum E2eScopeResolver implements ScopeResolver {

    /** 唯一实例。 */
    INSTANCE;

    /** 固定的作用域。 */
    private static final MemoryScope SCOPE = new MemoryScope("default", "e2e-agent");

    @Override
    public MemoryScope currentScope() {
        return SCOPE;
    }
}
