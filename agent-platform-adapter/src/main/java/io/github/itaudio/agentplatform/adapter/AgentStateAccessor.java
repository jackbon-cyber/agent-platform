package io.github.itaudio.agentplatform.adapter;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.state.AgentState;
import java.util.ArrayList;
import java.util.List;

/**
 * 框架智能体状态的平台侧访问器。
 *
 * <p>短期记忆的读写走框架的 {@code getContext()} / {@code contextMutable()}。
 *
 * <p><b>只暴露平台侧语义</b>：本类的公开方法一律以平台类型
 * （字符串列表、字符串）为返回类型 —— 既不外泄框架类型，
 * 也不返回 {@link Object} 句柄。
 * 先前版本曾以 {@code Object} 返回任务上下文与计划模式上下文，
 * 调用方可据此自行强转回框架类型 —— 那等于在适配层外开一道绕过边界的门；
 * 这两个死端已删除，工作记忆改由 {@code WorkingMemoryPort} 以框架无关动作承载。
 */
public final class AgentStateAccessor {

    /** 框架状态对象，框架类型不出现在本类的任何公开签名上。 */
    private final AgentState state;

    /**
     * 构造状态访问器。
     *
     * @param state 框架状态对象
     */
    AgentStateAccessor(AgentState state) {
        this.state = state;
    }

    /**
     * 返回短期记忆中的会话上下文。
     *
     * <p>每条消息以其文本内容表示；无文本内容的消息以空串占位，
     * 以保证上下文条数与框架侧的消息条数一致。
     *
     * @return 会话上下文文本列表；无状态时为空列表
     */
    public List<String> conversationContext() {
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

    /**
     * 追加一条消息到短期记忆。
     *
     * @param role 角色名，取值 {@code user} / {@code assistant} / {@code system}；
     *             取值不区分大小写，未知值按 {@code user} 处理
     * @param text 消息文本
     * @throws IllegalArgumentException 文本为 {@code null} 时抛出
     */
    public void appendToContext(String role, String text) {
        if (text == null) {
            throw new IllegalArgumentException("消息文本不能为空");
        }
        if (state == null) {
            return;
        }
        state.contextMutable().add(Msg.builderForRole(resolveRole(role)).textContent(text).build());
    }

    /**
     * 返回会话摘要。
     *
     * @return 摘要文本；无状态或尚未生成摘要时为 {@code null}
     */
    public String summary() {
        return state == null ? null : state.getSummary();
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
