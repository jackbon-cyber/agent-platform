package io.github.itaudio.agentplatform.adapter;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import java.util.function.Function;
import reactor.core.publisher.Flux;

/**
 * 子智能体留痕中间件 —— 在框架的行动环节捕获子智能体派发动作。
 *
 * <p><b>为什么用中间件而不是订阅事件流</b>：框架的事件流承载的是
 * 「工具调用开始 / 结束」这类<b>结果性</b>事件，其载荷<b>不含工具入参</b>；
 * 而「派了哪个子智能体」在入参里（{@code agent_spawn} 的 {@code agent_id}）。
 * 框架的 {@code onActing} 挂点拿到的是本轮的<b>工具调用清单</b>
 * （每个块带完整入参）—— 那是唯一能定位到具体子智能体的入口。
 *
 * <p><b>不影响事件流</b>：本中间件在调用下游之前先做留痕，
 * 然后把事件流<b>原样</b>透传 —— 事件的顺序、内容、终止语义均不受影响。
 *
 * <p><b>框架类型不出 adapter 包</b>：本类为<b>包级可见</b>
 * （实现框架的 {@link MiddlewareBase} 接口，签名必然含框架类型）。
 */
final class SubAgentTraceMiddleware implements MiddlewareBase {

    /** 留痕桥接。 */
    private final SubAgentCallTraceBridge bridge;

    /** 运行标识解析器 —— 由平台侧提供，框架事件本身不携带平台的运行标识。 */
    private final Function<RuntimeContext, String> runIdResolver;

    /**
     * 构造留痕中间件。
     *
     * @param bridge         留痕桥接；不可为 {@code null}
     * @param runIdResolver  运行标识解析器；不可为 {@code null}
     */
    SubAgentTraceMiddleware(
            SubAgentCallTraceBridge bridge, Function<RuntimeContext, String> runIdResolver) {
        if (bridge == null) {
            throw new IllegalArgumentException("子智能体留痕桥接不能为空");
        }
        if (runIdResolver == null) {
            throw new IllegalArgumentException("运行标识解析器不能为空");
        }
        this.bridge = bridge;
        this.runIdResolver = runIdResolver;
    }

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext runtimeContext,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        // 留痕在下游之前完成 ——
        // 「派发已发生」这件事先被记录，之后才轮到子任务真正执行。
        // 若把留痕放在下游之后，子任务执行期间的失败会先于留痕出现，
        // 排查时反而看不到「是派给谁的」。
        bridge.translate(input, runIdResolver.apply(runtimeContext));
        return next.apply(input);
    }
}
