package io.github.itaudio.agentplatform.spi.memory;

/**
 * 作用域解析器 —— 存储实现据此取得「当前作用域」。
 *
 * <p><b>为什么由存储实现注入，而不是由调用方传入过滤参数</b>（R-T5-1）：
 * spec 明令「检索 SHALL 强制作用域过滤且 SHALL NOT 依赖调用方自觉传入过滤参数」。
 * 若作用域是方法的入参，调用方就可能忘记传、传错、或传空 ——
 * 那时越权读取不会被系统阻止，只会被「没人传错」这种运气保护。
 * 把作用域收进存储实现、由实现自己解析并强制附加到查询条件，
 * 越权在结构上就不可能发生。
 *
 * <p><b>契约形状</b>：只暴露一个 {@code currentScope()} ——
 * 不给「指定某个作用域」的入口，因为那正是要消灭的口子。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface ScopeResolver {

    /**
     * 返回当前作用域。
     *
     * <p>实现方可在调用期间切换作用域（例如经请求上下文绑定当前租户与主体）；
     * 存储实现在每次读写时调用本方法取得作用域，
     * 因此作用域切换会立即对后续读写生效。
     *
     * @return 当前作用域；不可为 {@code null}
     * @throws IllegalStateException 当前无有效作用域时抛出
     */
    MemoryScope currentScope();
}
