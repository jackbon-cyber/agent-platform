package io.github.itaudio.agentplatform.spi.capability;

/**
 * 智能体句柄 —— 平台侧对「已装配好的智能体」的类型化引用。
 *
 * <p><b>为什么需要它</b>：框架的智能体类型无法出现在平台层的公开签名上，
 * 而智能体本身又必须能被上层（运行期）拿到并驱动。
 * 先前的做法是返回 {@link Object}（类型擦除）—— 那等于把框架对象
 * 以「说不清是什么」的形式交给调用方，调用方可以自行强转回框架类型，
 * 等于在适配边界上开一道门。
 *
 * <p>本接口以<b>平台类型</b>表达智能体句柄：调用方只拿到
 * {@link AgentHandle}，框架实现完全藏在实现类内部。
 *
 * <p><b>契约与擦除约束</b>：本接口不得新增返回 {@link Object}
 * 或框架对象的方法 —— 那等于在 SPI 上开一道绕过隔离层的门。
 */
public interface AgentHandle {

    /**
     * 判断句柄是否指向一个可用的智能体。
     *
     * @return 可用时为 {@code true}；无智能体实现时为 {@code false}
     */
    boolean available();

    /**
     * 返回智能体的名称。
     *
     * @return 智能体名称；无智能体实现时为空串
     */
    String name();

    /**
     * 返回智能体的描述。
     *
     * @return 智能体描述；无智能体实现时为空串
     */
    String description();
}
