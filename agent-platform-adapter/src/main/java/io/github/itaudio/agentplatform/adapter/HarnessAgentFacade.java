package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.AgentBuilder;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.HarnessAgent;
import java.util.List;
import java.util.function.Consumer;

/**
 * 智能体的框架无关门面 —— 平台侧唯一允许触碰框架的入口。
 *
 * <p>本类把框架 {@link HarnessAgent.Builder} 的 100+ 配置方法收敛为一组平台侧方法，
 * 每个方法内部调用框架对应 API，<b>框架类型不出现在任何公开签名上</b>。
 * 框架智能体句柄以平台类型 {@link AgentHandle} 返回，
 * 从而使 core 无需依赖任何 {@code io.agentscope.*} 构件。
 *
 * <p><b>为什么不用 {@link Object} 擦除</b>：擦除返回等于把框架对象
 * 以「说不清是什么」的形式交给调用方 —— 调用方可以自行强转回框架类型，
 * 那就是在适配边界上开一道门。类型化的 {@link AgentHandle} 让框架实现
 * 完全留在实现类内部。
 */
public final class HarnessAgentFacade {

    /** 框架智能体，框架类型不出现在本类的任何公开签名上。 */
    private final HarnessAgent agent;

    /** 平台侧状态访问器（默认会话）。 */
    private final AgentStateAccessor stateAccessor;

    /** 已声明的工具标识，按声明顺序。 */
    private final List<String> declaredToolIds;

    /** 智能体就绪后的运行期钩子，由构建器登记、在门面创建时触发。 */
    private final List<Consumer<AgentStateAccessor>> readyHooks;

    /**
     * 构造门面。
     *
     * @param agent 框架智能体；无框架实现时为 {@code null}
     * @param declaredToolIds 已声明的工具标识
     * @param readyHooks 智能体就绪钩子
     */
    private HarnessAgentFacade(
            HarnessAgent agent,
            List<String> declaredToolIds,
            List<Consumer<AgentStateAccessor>> readyHooks) {
        this.agent = agent;
        this.stateAccessor = new AgentStateAccessor(agent == null ? null : agent.getAgentState());
        this.declaredToolIds = List.copyOf(declaredToolIds);
        this.readyHooks = List.copyOf(readyHooks);
        for (Consumer<AgentStateAccessor> hook : this.readyHooks) {
            hook.accept(this.stateAccessor);
        }
    }

    /**
     * 由 spi 层构建器创建门面。
     *
     * <p>框架构建器的取用完全发生在 adapter 包内部：
     * <ol>
     *   <li>先以 {@code instanceof} 判定传入的构建器是否为 adapter 自身的框架实现
     *       {@link HarnessAgentBuilder}；</li>
     *   <li>再经其<b>包级可见</b>的访问器取得框架构建器。</li>
     * </ol>
     *
     * <p>SPI 接口上不提供任何取回框架对象的通道 —— 隔离由类型系统保证，
     * 而非依赖调用方自觉不去强转。
     *
     * <p>若传入的构建器不是框架实现（例如纯内存测试替身），则退化为「无框架」实现：
     * 门面仍然可用，但 {@link #build()} 返回 {@code null}，
     * 由 core 层据此拒绝装配并给出明确原因。
     *
     * @param b spi 层构建器
     * @return 智能体门面
     * @throws IllegalArgumentException 构建器为 {@code null} 时抛出
     */
    public static HarnessAgentFacade create(AgentBuilder b) {
        if (b == null) {
            throw new IllegalArgumentException("AgentBuilder 不能为空");
        }

        if (!(b instanceof HarnessAgentBuilder harnessBuilder)) {
            return new HarnessAgentFacade(null, List.of(), List.of());
        }

        HarnessAgent agent = harnessBuilder.frameworkBuilder().build();
        // 把会话状态提供者接入构建器 —— 记忆端口据此指向真实的框架状态。
        harnessBuilder.bindStateProvider(sessionId -> resolveState(agent, sessionId));
        return new HarnessAgentFacade(
                agent,
                harnessBuilder.declaredToolIds(),
                harnessBuilder.readyHooks());
    }

    /**
     * 解析指定会话的框架状态。
     *
     * @param agent 框架智能体；可为 {@code null}
     * @param sessionId 会话标识
     * @return 框架状态；不可用时为 {@code null}
     */
    private static AgentState resolveState(HarnessAgent agent, String sessionId) {
        if (agent == null) {
            return null;
        }
        if (sessionId == null
                || sessionId.isBlank()
                || FrameworkShortTermMemoryPort.DEFAULT_SESSION_ID.equals(sessionId)) {
            return agent.getAgentState();
        }
        return agent.getDelegate().getAgentState(null, sessionId);
    }

    /**
     * 构建并返回智能体句柄。
     *
     * <p>返回类型为平台侧的 {@link AgentHandle} ——
     * 框架智能体完全藏在实现类内部，调用方拿不到、也无从强转回框架类型。
     *
     * @return 智能体句柄；无框架实现时为一个「不可用」的句柄
     */
    public AgentHandle build() {
        return new FrameworkAgentHandle(agent);
    }

    /**
     * 返回状态访问器（默认会话）。
     *
     * @return 状态访问器
     */
    public AgentStateAccessor stateAccessor() {
        return stateAccessor;
    }

    /**
     * 返回指定会话的状态访问器。
     *
     * <p>框架的 {@code ReActAgent} 按 {@code (userId, sessionId)} 槽位隔离状态，
     * 不同会话的短期记忆互不可见 —— 这正是短期记忆「会话间隔离」的落点。
     *
     * @param sessionId 会话标识
     * @return 该会话的状态访问器；无框架实现时返回一个空状态的访问器
     */
    public AgentStateAccessor stateAccessor(String sessionId) {
        if (agent == null) {
            return new AgentStateAccessor(null);
        }
        return new AgentStateAccessor(agent.getDelegate().getAgentState(null, sessionId));
    }

    /**
     * 返回已声明的工具标识，按声明顺序。
     *
     * @return 工具标识列表
     */
    public List<String> declaredToolIds() {
        return declaredToolIds;
    }
}
