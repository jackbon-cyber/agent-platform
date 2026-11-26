package io.github.itaudio.agentplatform.core.registry;

/**
 * 能力依赖缺失异常 —— 声明的能力依赖了未被声明的能力。
 *
 * <p>异常消息 SHALL 指明缺失的能力标识。
 */
public class CapabilityMissingException extends RuntimeException {

    /** 依赖方能力标识。 */
    private final String dependentCapabilityId;

    /** 缺失的能力标识。 */
    private final String missingCapabilityId;

    /**
     * 构造异常。
     *
     * @param dependentCapabilityId 依赖方的能力标识
     * @param missingCapabilityId 缺失的能力标识
     */
    public CapabilityMissingException(String dependentCapabilityId, String missingCapabilityId) {
        super("能力依赖缺失: " + dependentCapabilityId + " 依赖的能力 " + missingCapabilityId + " 未被声明");
        this.dependentCapabilityId = dependentCapabilityId;
        this.missingCapabilityId = missingCapabilityId;
    }

    /**
     * 返回依赖方的能力标识。
     *
     * @return 能力标识
     */
    public String dependentCapabilityId() {
        return dependentCapabilityId;
    }

    /**
     * 返回缺失的能力标识。
     *
     * @return 能力标识
     */
    public String missingCapabilityId() {
        return missingCapabilityId;
    }
}
