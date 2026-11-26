package io.github.itaudio.agentplatform.core.registry;

import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;

/**
 * 能力未注册异常 —— 定义声明了尚未注册的能力标识。
 *
 * <p>异常消息 SHALL 指明未注册的能力标识。
 *
 * <p><b>为什么消息要区分「契约内但无实现」与「契约外拼写错误」</b>：
 * 能力标识全表是**契约**（plan 锁定 14 项，标识不得增删改拼写），
 * 其中部分标识（如 {@code rag.ontology}）<b>已登记但本仓库尚无能力实现</b>。
 * 声明了这类标识时，用户遇到的错误必须**可定位**：
 * 明确告诉他「这个能力还没实现」，而不是含糊的「未注册」。
 */
public class CapabilityNotRegisteredException extends RuntimeException {

    /** 未注册的能力标识。 */
    private final String capabilityId;

    /**
     * 构造异常。
     *
     * @param capabilityId 未注册的能力标识
     */
    public CapabilityNotRegisteredException(String capabilityId) {
        super(buildMessage(capabilityId));
        this.capabilityId = capabilityId;
    }

    /**
     * 构造可定位的异常消息。
     *
     * @param capabilityId 未注册的能力标识
     * @return 异常消息
     */
    private static String buildMessage(String capabilityId) {
        String prefix = "能力未注册: " + capabilityId;
        if (CapabilityConfigSchema.isKnownCapability(capabilityId)) {
            // 契约内的标识 —— 说明是「实现尚未提供」，而不是拼写错误。
            return prefix + " 尚未注册到能力注册表"
                    + "（该能力标识在契约全表内，但本仓库尚未提供能力实现 —— "
                    + "声明它不会静默生效，请在该能力交付后再声明）";
        }
        // 契约外的标识 —— 说明是拼写错误，并列出合法标识。
        return prefix + " 尚未注册到能力注册表"
                + "（且该标识不在能力契约全表内，可能拼写有误；"
                + "合法标识见 CapabilityConfigSchema.CAPABILITY_IDS）";
    }

    /**
     * 返回未注册的能力标识。
     *
     * @return 能力标识
     */
    public String capabilityId() {
        return capabilityId;
    }
}
