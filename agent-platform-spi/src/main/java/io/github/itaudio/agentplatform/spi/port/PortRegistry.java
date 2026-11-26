package io.github.itaudio.agentplatform.spi.port;

import java.util.List;
import java.util.Set;

/**
 * 端口注册表契约 —— 平台侧登记「有哪些实现可被装配期选中」。
 *
 * <p><b>注册单位是实现，不是端口</b>：注册表回答的是
 * 「这个端口当前有哪些候选实现」，端口本身由 {@link PortDescriptor}
 * 静态描述。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface PortRegistry {

    /**
     * 注册一个端口实现。
     *
     * <p><b>实现标识必须全局唯一</b>：重复注册 SHALL 被拒绝，
     * 后注册者不得静默覆盖先注册者 ——
     * 否则装配结果会依赖注册顺序，且被覆盖的实现去向不明。
     *
     * @param descriptor 实现描述；不可为 {@code null}
     * @throws IllegalArgumentException 描述为 {@code null}、标识重复，
     *         或降级实现的优先级排在同端口非降级实现之前时抛出
     */
    void register(PortImplementationDescriptor descriptor);

    /**
     * 返回指定端口的<b>全部</b>候选实现，按优先级升序（数值小者优先）。
     *
     * @param portId 端口标识；不可为空白
     * @return 实现描述列表；该端口无候选实现时返回空列表
     * @throws IllegalArgumentException 端口标识为空白时抛出
     */
    List<PortImplementationDescriptor> implementationsOf(String portId);

    /**
     * 返回全部<b>已注册</b>的实现标识集合。
     *
     * @return 实现标识集合
     */
    Set<String> registeredImplementationIds();

    /**
     * 返回至少登记了一个实现的<b>全部端口标识</b>集合。
     *
     * <p><b>为什么需要这个方法</b>：
     * 契约测试门禁需要「逐端口核对实现是否都已验证」，
     * 而 {@link #implementationsOf(String)} 只接受具体端口标识 ——
     * 没有「有哪些端口」这个问题就无法遍历。
     *
     * <p><b>为什么不从 {@link #registeredImplementationIds()} 反推</b>：
     * 反推需要对每个实现逐个端口扫描，复杂度随实现数平方增长，
     * 而且把「反推」这件事散落到调用方，会让每个调用方各写一遍。
     *
     * @return 端口标识集合；无注册实现时返回空集合
     */
    Set<String> registeredPortIds();
}
