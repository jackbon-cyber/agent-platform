package io.github.itaudio.agentplatform.spi.inbound;

/**
 * 事件登记结果 —— 显式区分「首次登记」与「重复投递」。
 *
 * <p><b>为什么要暴露 duplicate</b>：调用方需要知道这次请求是否触发了新 Turn，
 * 而不是把重复投递当成一次新的用户目标。
 *
 * @param event     已登记的事件事实（首次或既有）
 * @param duplicate 是否命中既有去重身份
 */
public record InboundEventRegistration(InboundEvent event, boolean duplicate) {

    /**
     * 紧凑构造。
     *
     * @throws IllegalArgumentException 事件为空时抛出
     */
    public InboundEventRegistration {
        if (event == null) {
            throw new IllegalArgumentException("事件事实不能为空");
        }
    }
}
