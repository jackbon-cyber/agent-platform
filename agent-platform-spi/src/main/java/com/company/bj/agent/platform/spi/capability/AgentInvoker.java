package com.company.bj.agent.platform.spi.capability;

/**
 * 智能体调用端口 —— 平台侧驱动「已装配好的智能体」的<b>框架无关契约</b>。
 *
 * <p><b>为什么端口在 spi 层</b>：真实实现必须落在 adapter（框架类型只允许出 adapter），
 * 而 adapter **不能依赖 runtime** —— 依赖链是 {@code core → adapter} 与
 * {@code runtime → core}，adapter 反向依赖 runtime 会成环。
 * 端口必须落在两者共同的下游，本层正是那个位置。
 * 同族的 {@link AgentHandle}（装配产出的句柄契约）也在本层，两者是同一族契约。
 *
 * <p><b>为什么签名里要有句柄</b>：先前签名只有 {@code (sessionId, input)}，
 * 表达不了「要调哪个智能体」—— 运行期在调用前装配出的句柄被随即丢弃，
 * 实现无从知道该驱动谁。句柄由 {@link AgentHandle}（平台类型）承载，
 * 调用方据此指定被调用的智能体。
 *
 * <p><b>零框架依赖约束</b>：本接口不得出现任何 {@code io.agentscope.*} 类型，
 * 也不得提供任何可用于取回框架对象的擦除访问器。
 */
public interface AgentInvoker {

    /**
     * 调用指定智能体。
     *
     * @param agent     被调用的智能体句柄；不可为 {@code null}
     * @param sessionId 会话标识；实现方据此隔离会话状态
     * @param input     用户输入
     * @return 调用结果
     */
    InvocationResult invoke(AgentHandle agent, String sessionId, String input);

    /**
     * 调用结果 —— 平台侧类型，不含任何框架制品。
     *
     * @param output  智能体输出文本
     * @param success 是否成功
     * @param error   失败原因；成功时为空串
     */
    record InvocationResult(String output, boolean success, String error) {

        /**
         * 构造成功结果。
         *
         * @param output 输出文本
         * @return 成功结果
         */
        public static InvocationResult success(String output) {
            return new InvocationResult(output == null ? "" : output, true, "");
        }

        /**
         * 构造失败结果。
         *
         * @param error 失败原因
         * @return 失败结果
         */
        public static InvocationResult failure(String error) {
            return new InvocationResult("", false, error == null ? "未知错误" : error);
        }
    }
}
