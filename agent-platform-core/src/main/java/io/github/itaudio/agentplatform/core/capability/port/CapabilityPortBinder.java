package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.spi.port.PortResolution;

/**
 * 端口绑定器 —— 把<b>端口解析结果</b>接到<b>能力侧</b>的落点上。
 *
 * <p><b>它回答的是「这个端口选中的实现，能力侧怎么用」</b>：
 * 端口层只回答「选了谁」，能力层回答「怎么用」——
 * 两者之间的这道缝，就是本接口。
 *
 * <p><b>为什么按端口一个实现</b>（架构约束 A3）：
 * 端口与能力侧的契约并非一一对应 ——
 * 例如 {@code knowledge.retriever} 端口的实现是
 * {@code KnowledgeRetrieverPort}，而能力侧用的是 {@code KnowledgeProvider}。
 * 因此绑定不是「把实例塞进同一个字段」，而是<b>做一次契约桥接</b>：
 * 端口实现适配成能力侧契约，再注册进能力侧的注册表。
 * 把这件事做成「一个端口一个绑定器」，而不是在装配类里堆
 * {@code if (portId.equals(...))}，是为了让新增端口有确定的落点，
 * 且新增端口时不需要改动已有分支。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型与平台自身的端口契约。
 */
public interface CapabilityPortBinder {

    /**
     * 返回本绑定器负责的<b>端口标识</b>。
     *
     * @return 端口标识
     */
    String portId();

    /**
     * 把解析结果绑定到能力侧。
     *
     * <p><b>不适用时应返回空</b>：端口已解析但能力侧没有对应落点时，
     * 返回空表示「本端口不参与能力侧接线」——
     * 这不是错误：例如 {@code eval.dataset} 供评测流程使用，
     * 不挂在任何智能体运行期能力上。
     *
     * @param resolution 端口解析结果；不可为 {@code null}
     * @param context    绑定上下文，提供端口实例与能力侧注册表的写入能力
     * @return 绑定结果描述；未绑定时返回空
     */
    java.util.Optional<PortBindingResult> bind(PortResolution resolution, PortBindingContext context);

    /**
     * 返回本绑定器支持的<b>能力侧配置键</b>取值集合。
     *
     * <p><b>为什么需要</b>：能力配置（如 {@code rag.generic.provider}）的取值
     * 必须与「端口实现标识」同源 —— 否则用户写了一个永远匹配不上的值，
     * 装配期才报错，而报错信息会指向「后端不可用」，把人引向错误方向。
     * 本方法让配置侧能反查「哪些取值是合法的」。
     *
     * @return 合法的配置取值集合
     */
    java.util.Set<String> supportedConfigValues();
}
