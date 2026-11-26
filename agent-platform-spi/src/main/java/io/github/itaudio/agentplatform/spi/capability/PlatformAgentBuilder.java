package io.github.itaudio.agentplatform.spi.capability;

import io.github.itaudio.agentplatform.spi.mcp.McpToolDescriptor;
import io.github.itaudio.agentplatform.spi.mcp.McpToolInvoker;
import java.util.List;
import java.util.Map;

/**
 * 平台侧智能体构建门面 —— SPI 层对「平台能力动作」的契约表达。
 *
 * <p><b>为什么在 spi 上开这个接口</b>（R-T4-F6）：记忆、权限、追踪三类能力
 * 需要在装配期对构建器下达<b>平台侧动作</b>（设置权限策略、启用追踪、
 * 取得运行期的记忆端口）。若 spi 不表达这些动作，core 里的能力就只能
 * 依赖 adapter 的具体构建器类型 —— 那会让「纯 SPI 替身」无法装配这四类能力，
 * 能力契约也就退化成了对某个具体实现的假设。
 *
 * <p><b>类型归属的解法</b>：本接口的方法签名只使用<b>平台类型</b>
 * （{@link PermissionPolicy}、{@link ShortTermMemoryPort}、
 * {@link WorkingMemoryPort} 与字符串工具名），不含任何框架类型，
 * 因此 spi 仍然满足零技术栈约束。
 *
 * <p><b>零擦除访问器约束</b>：本接口不得新增返回 {@link Object}
 * 或框架对象的方法 —— 那等于在 SPI 上开一道绕过隔离层的门。
 * 框架实现负责在<b>本接口之下</b>完成框架接线。
 */
public interface PlatformAgentBuilder extends AgentBuilder {

    /**
     * 设置平台侧权限策略。
     *
     * <p><b>语义</b>：{@code policy} 是无逐工具规则命中时的默认策略；
     * {@code perTool} 中显式声明的工具按其自身策略执行，优先级高于默认策略。
     * 各策略的完整语义见 {@link PermissionPolicy}。
     *
     * @param policy 默认权限策略；不可为 {@code null}
     * @param perTool 按工具声明的策略；可为 {@code null}（视为无显式规则）
     * @return 当前构建器
     * @throws IllegalArgumentException 策略为 {@code null} 时抛出
     */
    PlatformAgentBuilder permissionPolicy(PermissionPolicy policy, Map<String, PermissionPolicy> perTool);

    /**
     * 设置平台侧权限策略，并声明已知工具名清单。
     *
     * <p>默认策略为 {@link PermissionPolicy#DENY} 时，
     * 已知工具清单中的每个工具都会获得一条<b>显式拒绝规则</b> ——
     * 拒绝原因记录为「平台策略拒绝」，而非「用户不可用」（R-T4-F2）。
     *
     * @param policy 默认权限策略；不可为 {@code null}
     * @param perTool 按工具声明的策略；可为 {@code null}
     * @param knownTools 已知工具名清单；可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 策略为 {@code null} 时抛出
     */
    PlatformAgentBuilder permissionPolicy(
            PermissionPolicy policy, Map<String, PermissionPolicy> perTool, List<String> knownTools);

    /**
     * 启用链路追踪。
     *
     * <p>实现方负责挂载追踪中间件并保证幂等 ——
     * 重复调用只挂载一次。
     *
     * @return 当前构建器
     */
    PlatformAgentBuilder tracing();

    /**
     * 登记「智能体就绪」运行期钩子。
     *
     * <p>能力的 {@code apply} 在<b>装配期</b>执行，此时智能体实例尚不存在；
     * 本钩子把「智能体构建完成」这一刻的平台侧运行期上下文交给能力，
     * 使记忆类能力能在运行期真正读写会话状态。
     *
     * @param hook 运行期钩子；不可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 钩子为 {@code null} 时抛出
     */
    PlatformAgentBuilder onAgentReady(Runnable hook);

    /**
     * 返回短期记忆端口。
     *
     * <p><b>运行期可用</b>：实现方在智能体构建完成前返回一个
     * 延迟绑定的端口 —— 端口在智能体就绪后指向真实的框架状态载体，
     * 在此之前调用读写方法将得到「无状态」语义（不抛异常，读为空）。
     *
     * @return 短期记忆端口；不可为 {@code null}
     */
    ShortTermMemoryPort shortTermMemory();

    /**
     * 返回工作记忆端口。
     *
     * <p><b>运行期可用</b>：与 {@link #shortTermMemory()} 同理 ——
     * 返回的端口在智能体就绪后指向真实的框架任务/计划模式状态载体。
     *
     * <p><b>键值中间态的单一数据源</b>：端口的 {@code read} / {@code write} /
     * {@code clearTask} 操作<b>必须</b>落在传入的 {@code store} 上 ——
     * 不能另起一份内部存储。否则同一个 {@code (taskId, key)} 会在能力持有的
     * store 与端口内部各存一份，读哪条路径决定结果，记忆状态将不确定；
     * 且能力的 {@code clearTask} 承诺将只兑现一半。
     *
     * @param store 任务级键值中间态存储；不可为 {@code null}
     * @return 工作记忆端口；不可为 {@code null}
     * @throws IllegalArgumentException 存储为 {@code null} 时抛出
     */
    WorkingMemoryPort workingMemory(TaskMemoryStore store);

    /**
     * 注册来自外部 MCP 服务器的工具。
     *
     * <p><b>工具名即调用名</b>：注册时使用的名字是
     * {@link McpToolDescriptor#qualifiedName()}（<b>带命名空间前缀</b>）——
     * 「注册用哪个名字」与「调用时用哪个名字」因此必然一致，
     * 不存在「注册了带前缀的名字、模型却按原名调用」的错位。
     *
     * <p><b>实现方负责把平台契约接到框架工具容器</b>：
     * 框架类型不得出现在本方法的签名上。
     *
     * <p><b>幂等要求</b>：同一工具名重复注册 SHALL 被拒绝或覆盖，
     * 实现方不得产生同名重复工具。
     *
     * @param tools   待注册的工具描述列表；不可为 {@code null}
     * @param invoker 工具调用器（承载权限策略、限流与审计）；不可为 {@code null}
     * @return 当前构建器
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    PlatformAgentBuilder mcpTools(List<McpToolDescriptor> tools, McpToolInvoker invoker);

    /**
     * 登记子智能体声明。
     *
     * <p><b>语义</b>：父智能体把这些子智能体作为协作者 ——
     * 模型可按各自的职责描述把任务拆解并派发给他们。
     * 子智能体的权限从父级继承且只能收紧（由多智能体能力在装配期校验）。
     *
     * <p><b>为什么是 default 空实现</b>：本接口由纯 SPI 替身实现，
     * 而那些替身不关心子智能体。给一个 default 空实现，
     * 让「不关心多智能体」的替身无需改动即可继续工作；
     * 真正要支持子智能体的实现（adapter 侧）覆盖它。
     *
     * <p><b>幂等要求</b>：重复调用 SHALL NOT 产生重复的子智能体登记。
     * 该幂等由<b>实现方</b>保证 —— 实现方所对接的底层构建器可能是
     * 「追加」语义（重复调用会再追加一批），实现方需自行判重，
     * 使重复登记同一份清单不产生任何额外登记。
     *
     * <p><b>框架类型不得出现在本方法的签名上</b> ——
     * 子智能体声明用平台类型 {@link SubAgentDeclaration} 表达，
     * 由实现方在<b>本接口之下</b>翻译成框架声明。
     *
     * @param subAgents 子智能体声明清单；可为 {@code null} 或空（视为无子智能体）
     * @return 当前构建器
     */
    default PlatformAgentBuilder subagents(List<SubAgentDeclaration> subAgents) {
        return this;
    }

    /**
     * 登记子智能体调用留痕的出口。
     *
     * <p><b>语义</b>：父智能体派发子任务时，经本出口记录一条留痕，
     * 使「子任务失败」可定位到<b>具体是哪个子智能体</b>。
     *
     * <p><b>为什么是 default 空实现</b>：与 {@link #subagents(List)} 同理 ——
     * 纯 SPI 替身不关心留痕，不该因新增契约而被迫改动。
     *
     * <p><b>实现方负责把框架事件接到本出口</b>：
     * 框架类型不得出现在本方法的签名上。
     *
     * <p><b>幂等要求</b>：重复登记 SHALL NOT 产生重复的留痕通道。
     *
     * @param sink 留痕出口；可为 {@code null}（视为不留痕）
     * @return 当前构建器
     */
    default PlatformAgentBuilder subAgentTraceSink(SubAgentTraceSink sink) {
        return this;
    }
}
