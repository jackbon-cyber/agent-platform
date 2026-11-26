package io.github.itaudio.agentplatform.spi.port;

/**
 * 能力自述接口 —— 端口实现<b>如实声明</b>自己具备哪些能力维度。
 *
 * <p><b>为什么需要这个共同父接口</b>：
 * 各端口契约（{@code MessageBusPort}、{@code KnowledgeRetrieverPort} 等）
 * 彼此独立，各自声明了 {@link #capability()} ——
 * 这符合「一个端口一份契约」的形态。
 * 但装配期需要一份<b>统一</b>的能力读取入口：
 * 装配器面对的是「任意端口的实现」，不是某个具体端口类型。
 * 没有共同父接口时，装配器只能逐端口写一遍类型判断 ——
 * 那是「用 if 堆砌」的另一种形态，且每加一个端口就要改装配器。
 *
 * <p><b>它不改变任何既有实现的写法</b>：
 * 实现类已经在实现各自端口的 {@code capability()}，
 * 继承本接口后那一个方法自动满足本接口 ——
 * 实现类<b>零改动</b>，接口继承是纯粹的「收敛类型」。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的 {@link PortCapability}。
 */
public interface CapabilityAware {

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：装配期据此判定兼容性，
     * 运行期据此判定「能不能降级」。
     * 未声明某个维度不等于「不支持」，只代表「没说」——
     * 但那会让装配期无法判定，因此实现应当<b>把能判定的都声明出来</b>。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();
}
