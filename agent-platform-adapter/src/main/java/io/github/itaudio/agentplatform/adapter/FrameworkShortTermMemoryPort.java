package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spi.capability.ShortTermMemoryPort;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 短期记忆端口的框架实现 —— 把框架的 {@code AgentState.context}
 * 适配为 SPI 的 {@link ShortTermMemoryPort} 契约。
 *
 * <p><b>延迟绑定</b>：端口在智能体构建完成前就交给能力持有，
 * 但框架智能体此刻尚不存在。故本实现持有一个<b>状态解析函数</b>，
 * 由门面在智能体就绪时把真实的状态提供者接入；
 * 在此之前，读写落到「无状态」语义（读为空、写忽略），不抛异常。
 *
 * <p><b>框架类型不出现在公开签名上</b>：状态解析函数的类型是
 * {@code Function<String, AgentState>} —— 该类型只出现在<b>包级可见</b>的
 * 构造器上，对外公开的实现类不暴露任何框架类型。
 */
final class FrameworkShortTermMemoryPort implements ShortTermMemoryPort {

    /** 默认会话标识 —— 框架的默认槽位。 */
    static final String DEFAULT_SESSION_ID = "default";

    /** 会话标识 → 框架状态提供者。 */
    private final Function<String, AgentState> stateProvider;

    /**
     * 构造端口。
     *
     * @param stateProvider 按会话标识解析框架状态；可为 {@code null}（无状态语义）
     */
    FrameworkShortTermMemoryPort(Function<String, AgentState> stateProvider) {
        this.stateProvider = stateProvider;
    }

    @Override
    public void append(String sessionId, String role, String text) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        if (text == null) {
            throw new IllegalArgumentException("消息文本不能为空");
        }
        AgentState state = resolve(sessionId);
        if (state == null) {
            return;
        }
        state.contextMutable().add(Msg.builderForRole(resolveRole(role)).textContent(text).build());
    }

    @Override
    public List<String> conversationContext(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("会话标识不能为空");
        }
        AgentState state = resolve(sessionId);
        if (state == null) {
            return List.of();
        }
        List<String> context = new ArrayList<>();
        for (Msg message : state.getContext()) {
            String text = message.getTextContent();
            context.add(text == null ? "" : text);
        }
        return List.copyOf(context);
    }

    @Override
    public List<String> conversationContext() {
        return conversationContext(DEFAULT_SESSION_ID);
    }

    /**
     * 解析指定会话的框架状态。
     *
     * @param sessionId 会话标识
     * @return 框架状态；不可用时为 {@code null}
     */
    private AgentState resolve(String sessionId) {
        if (stateProvider == null) {
            return null;
        }
        return stateProvider.apply(sessionId);
    }

    /**
     * 把角色名解析为框架角色枚举。
     *
     * @param role 角色名
     * @return 框架角色枚举
     */
    private static MsgRole resolveRole(String role) {
        if (role == null) {
            return MsgRole.USER;
        }
        return switch (role.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "assistant" -> MsgRole.ASSISTANT;
            case "system" -> MsgRole.SYSTEM;
            default -> MsgRole.USER;
        };
    }
}
