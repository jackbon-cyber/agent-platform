package io.github.itaudio.agentplatform.spi.governance;

/**
 * 智能体句柄缓存的失效端口 —— 治理面在版本指针变更后通知运行期丢弃旧句柄。
 *
 * <p><b>为什么需要这个端口</b>：运行期把装配好的智能体句柄按
 * 「名称@版本」缓存起来（装配要跑完整的能力校验与拓扑排序，
 * 每次交互都重装配既慢又没意义）。
 * 但一旦<b>生效版本指针</b>变了（发布、回滚、归档），
 * 缓存里的旧句柄就<b>不再对应</b>当前生效的定义 ——
 * 回滚到 1.0.0 后运行时仍跑 1.1.0 的配置，就是这类失配的典型症状。
 *
 * <p><b>为什么是端口而不是直接依赖运行期实现</b>：
 * 治理面（server 模块）不该反向依赖运行期（runtime 模块）的具体实现。
 * 本端口放在 spi 里，两侧都只依赖契约，依赖方向保持单向。
 *
 * <p><b>零技术栈类型</b>：只用 JDK 类型，方法参数与返回值都是字符串或 void。
 */
public interface AgentHandleCache {

    /**
     * 丢弃某个智能体的全部已装配句柄。
     *
     * <p>实现 SHALL <b>精确匹配</b>智能体名称 ——
     * 名称本身可以包含 {@code @}，用前缀匹配会让一个智能体的失效
     * 误伤另一个（如清 {@code a} 时连带清掉 {@code a@b}）。
     *
     * @param agentName 智能体名称
     */
    void evict(String agentName);

    /**
     * 无操作实现 —— 供不需要缓存的装配场景使用。
     *
     * <p>用于「按名称查版本」的只读场景：
     * 那条路径不持有句柄缓存，失效通知对它无意义。
     */
    final class NoOp implements AgentHandleCache {

        /** 单例。 */
        public static final NoOp INSTANCE = new NoOp();

        private NoOp() {
        }

        @Override
        public void evict(String agentName) {
            // 无缓存可失效。
        }
    }
}
