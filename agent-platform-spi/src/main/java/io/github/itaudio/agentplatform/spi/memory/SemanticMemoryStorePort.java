package io.github.itaudio.agentplatform.spi.memory;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;

/**
 * 语义记忆存储端口 —— 第 11 层的<b>语义记忆</b>可插拔边界。
 *
 * <p><b>与既有 {@link LongTermStore} 的关系</b>（design 缺口实测）：
 * 缺口表指出「只有 {@code LongTermStore}（<b>无 pgvector 维度绑定</b>），
 * 无「语义记忆存储」独立端口」。
 * 本端口因此<b>继承</b> {@link LongTermStore}，只补上它缺的那一件事：
 * <b>能力声明</b>。
 *
 * <p><b>为什么是继承而不是另起一套并行契约</b>：
 * 语义记忆的存取语义与通用长期记忆<b>完全一致</b> ——
 * 写入、检索、按标识读取、软删除、归档查询、归并，
 * 六件事的语义、参数形状与错误口径都相同。
 * 若另立一套方法名，两侧就会<b>各自漂移</b>：
 * core 里先出现一个「语义记忆专用服务」，随后通用长期记忆也要加同样的方法，
 * 平台里就有两套记忆存取心智 ——
 * 那正是 design D5 要避免的「两套契约」。
 *
 * <p>真正的区别只有一处：<b>向量维度绑定</b>。
 * 通用长期记忆不关心向量；
 * 语义记忆以嵌入向量为索引，必须声明其向量维度
 * （{@link PortCapability#VECTOR_DIMENSION}），
 * 装配期据此与智能体定义的要求比对 ——
 * 维度不匹配时在<b>装配期</b>失败，
 * 而不是等到运行期查出来的结果全是噪声。
 * 降级实现（不依赖向量服务）<b>不声明</b>该维度，
 * 它的降级事实由 {@link PortCapability#DEGRADED} 如实暴露。
 *
 * <p><b>作用域由存储层强制附加</b>（R-T5-1，与 {@link ScopeResolver} 同一口径）：
 * 本端口<b>没有</b>「按指定主体检索」的方法 ——
 * 想按别的主体读记忆，唯一路径是先切换 {@link ScopeResolver} 的当前作用域。
 * 作用域若是入参，越权就只靠「没人传错」保护。
 *
 * <p><b>技术栈可替换</b>：本契约的签名、返回类型与异常类型中
 * <b>禁止出现</b>任何数据库 / 向量库 / 记忆框架客户端类型。
 *
 * <p><b>零技术栈</b>：本接口只用 JDK 类型。
 */
public interface SemanticMemoryStorePort extends LongTermStore, CapabilityAware {

    /** 端口标识。 */
    String PORT_ID = "memory.semantic";

    /** 能力维度键名 —— 声明本实现是否支持记忆归并。 */
    String SUPPORTS_CONSOLIDATION = "supportsConsolidation";

    /** 能力维度键名 —— 声明本实现是否支持权重衰减。 */
    String SUPPORTS_DECAY = "supportsDecay";

    /**
     * 能力维度键名 —— 声明本实现是否为降级实现。
     *
     * <p><b>为什么指向平台级常量而不是自己定义一个字面量</b>：
     * 降级快照与降级指标都是<b>跨端口</b>的 ——
     * 各端口自带一份字面量，键名迟早漂移，
     * 于是「这个实现是不是降级的」没有统一判据，
     * 装配期与运行期各认一套，降级事实就在快照里被漏记。
     */
    String DEGRADED = PortCapability.DEGRADED;

    /**
     * 返回本实现声明的能力维度。
     *
     * <p><b>必须如实声明</b>：
     * 语义记忆的实现应声明其嵌入向量维度
     * （{@link PortCapability#VECTOR_DIMENSION}），
     * 装配期据此与定义要求比对；
     * 降级实现不应声明该维度，
     * 且必须声明 {@code degraded = "true"}。
     *
     * @return 能力维度；不可为 {@code null}
     */
    PortCapability capability();
}
