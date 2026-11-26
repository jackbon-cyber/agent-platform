package io.github.itaudio.agentplatform.core.registry;

/**
 * 能力标识冲突异常 —— 声明的能力集中存在互斥的能力对。
 *
 * <p>异常消息 SHALL 同时指明冲突的两个能力标识。
 */
public class CapabilityConflictException extends RuntimeException {

    /** 冲突的第一个能力标识。 */
    private final String firstCapabilityId;

    /** 冲突的第二个能力标识。 */
    private final String secondCapabilityId;

    /**
     * 构造异常。
     *
     * @param firstCapabilityId 冲突的第一个能力标识
     * @param secondCapabilityId 冲突的第二个能力标识
     */
    public CapabilityConflictException(String firstCapabilityId, String secondCapabilityId) {
        super("能力互斥冲突: " + firstCapabilityId + " 与 " + secondCapabilityId + " 不可同时启用");
        this.firstCapabilityId = firstCapabilityId;
        this.secondCapabilityId = secondCapabilityId;
    }

    /**
     * 返回冲突的第一个能力标识。
     *
     * @return 能力标识
     */
    public String firstCapabilityId() {
        return firstCapabilityId;
    }

    /**
     * 返回冲突的第二个能力标识。
     *
     * @return 能力标识
     */
    public String secondCapabilityId() {
        return secondCapabilityId;
    }
}
