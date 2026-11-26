package io.github.itaudio.agentplatform.spi.capability;

import java.util.List;

/**
 * 短期记忆端口 —— 会话内对话缓冲的框架无关读写契约（R-T4-F1）。
 *
 * <p><b>为什么是端口而不是直接操作框架状态</b>：短期记忆的真实载体是框架的
 * {@code AgentState.context}，而框架类型不得越过隔离层。
 * 端口把「追加消息 / 读取会话上下文 / 按会话隔离」这组动作
 * 表达为<b>纯平台契约</b>，由 adapter 实现、由 core 的能力持有与暴露。
 *
 * <p><b>端口归能力所有</b>：端口实例由 {@code ShortTermMemoryCapability}
 * 持有并对外暴露 —— 调用方经能力取得端口，不直接触碰 adapter 门面。
 * 这使「能力确实可用」成为可断言的事实，而不是「碰巧相邻的组件能读写」。
 *
 * <p><b>会话隔离</b>：框架按 {@code (userId, sessionId)} 槽位隔离状态，
 * 不同会话的对话缓冲互不可见；端口的每个方法都携带会话标识。
 */
public interface ShortTermMemoryPort {

    /**
     * 追加一条消息到指定会话的短期记忆。
     *
     * @param sessionId 会话标识；不可为空白
     * @param role      角色名，取值 {@code user} / {@code assistant} / {@code system}
     * @param text      消息文本；不可为 {@code null}
     * @throws IllegalArgumentException 会话标识为空白或文本为 {@code null} 时抛出
     */
    void append(String sessionId, String role, String text);

    /**
     * 读取指定会话的对话上下文。
     *
     * @param sessionId 会话标识；不可为空白
     * @return 对话上下文文本列表；无内容时为空列表
     * @throws IllegalArgumentException 会话标识为空白时抛出
     */
    List<String> conversationContext(String sessionId);

    /**
     * 返回默认会话（无会话标识）的对话上下文。
     *
     * @return 对话上下文文本列表；无内容时为空列表
     */
    List<String> conversationContext();
}
