package io.github.itaudio.agentplatform.spi.port;

/**
 * 端口实现描述 —— <b>注册与选择</b>的单位。
 *
 * <p><b>它是「谁实现了哪个端口、以什么能力、在什么优先级下」的唯一载体</b>：
 * 注册表收的是它，解析器选的是它，装配快照记录的也是它。
 *
 * <p><b>优先级的方向</b>：数值<b>越小越优先</b>。
 * 这与「数字大者优先」的直觉相反，但它让「默认实现 = 最小值」
 * 与「降级实现必须排在非降级实现之后」两条规则在同一方向上成立 ——
 * 降级实现的优先级必须<b>严格大于</b>同端口所有非降级实现。
 *
 * <p><b>降级必须显式</b>：{@link #degradation()} 为 {@code true} 的实现
 * 只在没有任何非降级实现可用时才被选中，且被选中时解析结果会标记降级 ——
 * 降级绝不静默。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param id           实现标识；全局唯一，不可为空白
 * @param portId       所属端口标识；不可为空白
 * @param capability   该实现声明的能力维度；缺省时视为空能力集
 * @param degradation  该实现是否为降级实现
 * @param priority     同端口内的优先级；数值越小越优先，不可为负
 */
public record PortImplementationDescriptor(
        String id,
        String portId,
        PortCapability capability,
        boolean degradation,
        int priority) {

    /**
     * 规范化构造：校验必填字段、冻结能力维度并去除首尾空白。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public PortImplementationDescriptor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("端口实现标识不能为空");
        }
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (priority < 0) {
            throw new IllegalArgumentException("端口实现优先级不能为负数: " + priority);
        }
        id = id.trim();
        portId = portId.trim();
        capability = capability == null ? PortCapability.of() : capability;
    }
}
