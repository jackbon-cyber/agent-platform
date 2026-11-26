package io.github.itaudio.agentplatform.spi.governance;

/**
 * 会话状态。
 *
 * <p>状态机是<b>单向</b>的：{@code ACTIVE} 可以转为 {@code TERMINATED}，
 * 反向不可 —— 终止后的会话不再接受新输入。
 */
public enum SessionState {

    /** 活跃：可接受输入，可续用。 */
    ACTIVE,

    /** 已终止：拒绝新输入，状态不再变化。 */
    TERMINATED
}
