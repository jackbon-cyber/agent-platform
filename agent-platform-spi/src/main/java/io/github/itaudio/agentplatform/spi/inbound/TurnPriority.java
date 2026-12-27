package io.github.itaudio.agentplatform.spi.inbound;

/**
 * Turn 优先级 —— 决定事件在同一会话队列中的相对顺序。
 *
 * <p><b>为什么只区分用户直接指令</b>：用户中途纠偏应当优先于定时/外部事件；
 * 外部不可信内容不得借插队绕过这一边界。
 */
public enum TurnPriority {

    /** 普通事件：按到达顺序排队或合并。 */
    NORMAL,

    /** 用户直接指令：在下一个 Turn 优先执行。 */
    USER_INTERRUPT;

    /**
     * 依据事件来源推导优先级。
     *
     * @param trustLevel 来源可信度
     * @return 用户直接输入返回 {@code USER_INTERRUPT}，其余返回 {@code NORMAL}
     */
    public static TurnPriority fromTrust(InboundEventSourceTrust trustLevel) {
        if (trustLevel == null) {
            throw new IllegalArgumentException("来源可信度不能为空");
        }
        return trustLevel.isUserDirective() ? USER_INTERRUPT : NORMAL;
    }
}
