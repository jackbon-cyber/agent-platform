package io.github.itaudio.agentplatform.spi.port;

import java.util.function.Supplier;

/**
 * 端口实现的<b>部署侧供给</b>契约 —— 把「这个实现是谁」与「这个实例怎么造出来」绑在一起。
 *
 * <p><b>为什么需要它</b>：
 * {@link PortImplementationDescriptor} 只描述实现（标识、端口、优先级、降级身份），
 * 但平台要真正用起来还需要<b>实例</b>。
 * 而实例的构造依赖<b>部署环境</b> ——
 * 消息总线实现要知道 broker 地址，检索实现要知道向量库地址与嵌入维度，
 * 模型实现要知道 endpoint 与 API Key。
 * 这些参数在<b>编译期</b>一概未知，只在部署时才知道。
 *
 * <p><b>为什么是「供给」而不是「实例」</b>：
 * 装配期会解析出「本次要用哪个实现」，
 * 但解析发生时未必需要实例本身（例如装配快照只需要描述与能力维度）。
 * 把实例做成<b>延迟供给</b>，让「选择」与「构造」解耦：
 * <ul>
 *   <li>选择发生在装配期，按四级优先级链确定；</li>
 *   <li>构造发生在真正要用时，由部署侧提供的参数驱动。</li>
 * </ul>
 * 这样装配期不会被迫去连数据库、连 broker —— 那会让「装配」变成「启动依赖检查」，
 * 而平台恰恰要求「依赖不可用时切到降级实现」而不是启动失败。
 *
 * <p><b>零技术栈</b>：本契约只用 JDK 类型 ——
 * 它不出现任何厂商客户端类型，实例的具体类型由 {@link Supplier} 承载。
 *
 * @param portId            端口标识；不可为空白
 * @param implementationId  实现标识；不可为空白
 * @param degradation       该实现是否为降级实现
 * @param priority          同端口内的优先级；数值越小越优先，不可为负
 * @param instanceSupplier  实例供给函数；不可为 {@code null}
 */
public record PortImplementationSupplier(
        String portId,
        String implementationId,
        boolean degradation,
        int priority,
        Supplier<?> instanceSupplier) {

    /**
     * 规范化构造：校验必填字段并去除首尾空白。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public PortImplementationSupplier {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("实现标识不能为空");
        }
        if (instanceSupplier == null) {
            throw new IllegalArgumentException("实例供给函数不能为空");
        }
        if (priority < 0) {
            throw new IllegalArgumentException("实现优先级不能为负数: " + priority);
        }
        portId = portId.trim();
        implementationId = implementationId.trim();
    }

    /**
     * 构造一个非降级实现的供给。
     *
     * @param portId           端口标识
     * @param implementationId 实现标识
     * @param priority         优先级；数值越小越优先
     * @param instanceSupplier 实例供给函数
     * @return 供给描述
     */
    public static PortImplementationSupplier of(
            String portId,
            String implementationId,
            int priority,
            Supplier<?> instanceSupplier) {
        return new PortImplementationSupplier(portId, implementationId, false, priority, instanceSupplier);
    }

    /**
     * 构造一个降级实现的供给。
     *
     * <p><b>降级身份必须显式声明</b>：它决定装配期「有没有正路可用」的判定，
     * 也决定装配快照里是否记录降级事实 ——
     * 静默降级比直接失败更危险。
     *
     * @param portId           端口标识
     * @param implementationId 实现标识
     * @param priority         优先级；必须严格大于同端口的非降级实现
     * @param instanceSupplier 实例供给函数
     * @return 供给描述
     */
    public static PortImplementationSupplier degradation(
            String portId,
            String implementationId,
            int priority,
            Supplier<?> instanceSupplier) {
        return new PortImplementationSupplier(portId, implementationId, true, priority, instanceSupplier);
    }

    /**
     * 供给一个实例。
     *
     * <p><b>为什么这里做类型擦除</b>：本契约属于 SPI 层，
     * 它不能出现具体端口的类型参数（否则每个端口都要在 SPI 里各写一份供给契约）。
     * 调用方拿到实例后自行转型 ——
     * 转型失败是<b>部署侧的错误</b>（供给函数返回了错误类型的实例），
     * 那个错误在供给点就已经能定位，不必在 SPI 里提前泛化。
     *
     * @return 供给的实例
     */
    public Object supply() {
        return instanceSupplier.get();
    }

    /**
     * 把本供给转成<b>不依赖实例</b>的描述。
     *
     * <p><b>为什么转换时丢掉能力维度</b>：
     * 能力维度里有<b>实例派生</b>的值（例如检索实现的向量维度来自嵌入策略）。
     * 在装配期还没有实例时只能留空 ——
     * 能力维度的<b>校验</b>发生在实例供给之后（见 {@code PortAssemblyResolver}），
     * 那时才有真实取值可比对。
     *
     * @return 实现描述
     */
    public PortImplementationDescriptor toDescriptor() {
        return new PortImplementationDescriptor(
                implementationId, portId, PortCapability.of(), degradation, priority);
    }
}
