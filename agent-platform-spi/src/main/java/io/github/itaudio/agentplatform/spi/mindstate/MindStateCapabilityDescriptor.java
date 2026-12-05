package io.github.itaudio.agentplatform.spi.mindstate;

/**
 * 心智状态端口族的能力<b>探测项</b> —— 装配期据此判定「所选实现够不够用」。
 *
 * <p><b>为什么是枚举而不是散落的字符串常量</b>：
 * 能力探测项是<b>跨实现共享</b>的键名 ——
 * 装配期拿智能体定义的<b>要求</b>去比对实现<b>声明</b>的值，
 * 两边必须用同一份拼写才能比对成功。
 * 散落的字面量迟早漂移，而漂移的表现是
 * 「装配期以为不支持，实际支持」或反过来 ——
 * 前者让本该可用的智能体装配失败，后者让装配<b>悄悄放行</b>一个不满足要求的实现。
 * 枚举把「键名与它的含义」绑在一起，漂移无从发生。
 *
 * <p><b>为什么心智状态与意图推理共用一份枚举</b>：
 * 两者是<b>同一层</b>（心智状态层）的两个端口，能力探测的<b>形态</b>一致 ——
 * 都是「键值对的维度声明」，都由 {@code PortCapability} 承载。
 * 各写一份枚举只会让两份名单各自漂移，
 * 而它们服务的是同一个装配期比对流程。
 *
 * <p><b>零技术栈</b>：本枚举只用 JDK 类型。
 */
public enum MindStateCapabilityDescriptor {

    /**
     * 支持的状态维度数 —— 心智状态实现声明自己能组织多少个维度。
     *
     * <p>取值是十进制字符串（如 {@code "5"}）；未声明即「没说」，不等于「不支持」。
     */
    SUPPORTED_DIMENSION_COUNT("supportedDimensionCount"),

    /** 是否支持置信度更新 —— 实现声明能否在状态演进中调整置信度。 */
    SUPPORTS_CONFIDENCE_UPDATE("supportsConfidenceUpdate"),

    /** 是否支持按证据重算 —— 实现声明能否由更正后的原始证据重算状态。 */
    SUPPORTS_EVIDENCE_RECOMPUTATION("supportsEvidenceRecomputation"),

    /** 是否产出结构化意图 —— 意图推理实现声明产出的是值对象而非散文。 */
    PRODUCES_STRUCTURED_INTENT("producesStructuredIntent"),

    /** 是否支持依据标注 —— 意图推理实现声明能否标注所依据的状态标识。 */
    SUPPORTS_BASIS_ANNOTATION("supportsBasisAnnotation"),

    /** 推理开销等级 —— 意图推理实现声明自身的开销档位（如 {@code "light"}）。 */
    REASONING_COST_LEVEL("reasoningCostLevel");

    /** 能力维度键名 —— 写入 {@code PortCapability} 时使用。 */
    private final String key;

    MindStateCapabilityDescriptor(String key) {
        this.key = key;
    }

    /**
     * 返回该探测项在 {@code PortCapability} 中的键名。
     *
     * @return 键名；不可为空白
     */
    public String key() {
        return key;
    }
}
