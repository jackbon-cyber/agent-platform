package io.github.itaudio.agentplatform.spi.port;

/**
 * 端口解析结果 —— 装配期<b>实际选中</b>哪个实现的结果。
 *
 * <p><b>它回答的是「这次装配用了谁、是不是降级、带了什么能力」</b>，
 * 是装配快照的直接数据来源 —— 快照据此记录每个端口的落点，
 * 使「装配结果」事后可追溯。
 *
 * <p><b>降级显式可见</b>：{@link #degraded()} 为 {@code true} 时，
 * {@link #degradationReason()} 必须说明降级原因 ——
 * 降级绝不允许静默发生。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param portId           端口标识
 * @param implementationId 选中的实现标识
 * @param degraded         本次选择是否为降级实现
 * @param degradationReason 降级原因；未降级时为 {@code null}
 * @param capability       选中实现声明的能力维度；缺省时视为空能力集
 */
public record PortResolution(
        String portId,
        String implementationId,
        boolean degraded,
        String degradationReason,
        PortCapability capability) {

    /**
     * 规范化构造：能力维度缺省时补齐为空能力集。
     *
     * <p><b>为什么必须补齐</b>：解析结果会被写进装配快照并落盘；
     * 一个 {@code null} 能力会在快照反序列化时炸掉，
     * 而那时的报错信息与真正的装配问题无关。
     */
    public PortResolution {
        capability = capability == null ? PortCapability.of() : capability;
    }
}
