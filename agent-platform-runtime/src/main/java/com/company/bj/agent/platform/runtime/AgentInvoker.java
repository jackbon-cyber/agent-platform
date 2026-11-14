package com.company.bj.agent.platform.runtime;

/**
 * 智能体调用端口 —— 平台运行期调用智能体的<b>框架无关契约</b>。
 *
 * <p><b>为什么不直接调框架</b>：框架的调用 API 带框架类型
 * （消息块、流式响应等）。runtime 若直接引用它们，框架类型就出了 adapter。
 * 本端口把调用抽象为「输入一段文本，产出一段文本」，
 * 框架实现留在 adapter —— runtime 的字节码里不出现 {@code io/agentscope}。
 *
 * <p><b>为什么不是 {@code Object handle(String input)}</b>（plan 原稿）：
 * 返回 {@code Object} 等于开一道擦除门 —— 调用方能自行强转回框架类型，
 * 绕过隔离层。这里返回 {@link InvocationResult}，
 * 是平台自己的类型，承载文本结果与成功/失败状态。
 */
public interface AgentInvoker {

    /**
     * 调用智能体。
     *
     * @param sessionId 会话标识；实现方据此隔离会话状态
     * @param input     用户输入
     * @return 调用结果
     */
    InvocationResult invoke(String sessionId, String input);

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
