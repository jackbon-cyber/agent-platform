package io.github.itaudio.agentplatform.spec.official;

import java.util.List;

/**
 * 既有「Markdown 文件 + YAML 前置元数据」格式的智能体声明。
 *
 * <p><b>格式</b>：
 * <pre>
 * ---
 * description: 一名客服助手
 * model: gpt-4.1
 * maxIters: 10
 * tools: [knowledge-search, ticket-create]
 * skills: [refund-policy]
 * workspace:
 *   mode: shared
 *   path: /workspace
 * compaction:
 *   triggerMessages: 40
 *   keepMessages: 10
 * ---
 * 你是一名客服助手，负责解答产品问题。
 * </pre>
 *
 * <p><b>字段语义</b>：
 * <ul>
 *   <li>{@code description} —— <b>必需</b>。缺少它即转换失败（见 {@link OfficialSpecConverter}）。</li>
 *   <li>{@code model} —— 模型标识。</li>
 *   <li>{@code maxIters} / {@code steps} —— 最大迭代次数；两者都写时 {@code steps} 优先。</li>
 *   <li>{@code tools} —— 工具清单。</li>
 *   <li>{@code skills} —— 技能清单。</li>
 *   <li>{@code workspace.mode} / {@code workspace.path} —— 工作区模式与路径。</li>
 *   <li>{@code compaction.triggerMessages} / {@code compaction.keepMessages} —— 上下文压缩策略。</li>
 * </ul>
 *
 * @param name          智能体名称（缺省由文件名推导）
 * @param description   描述（必需）
 * @param model         模型标识
 * @param maxIters      最大迭代次数
 * @param tools         工具清单
 * @param skills        技能清单
 * @param workspaceMode 工作区模式
 * @param workspacePath 工作区路径
 * @param compaction    上下文压缩策略
 * @param inlineBody    正文（内联系统提示词）
 */
public record OfficialSpec(
        String name,
        String description,
        String model,
        Integer maxIters,
        List<String> tools,
        List<String> skills,
        String workspaceMode,
        String workspacePath,
        CompactionSpec compaction,
        String inlineBody) {

    /**
     * 上下文压缩策略。
     *
     * @param triggerMessages 触发压缩的消息条数
     * @param keepMessages    压缩后保留的消息条数
     */
    public record CompactionSpec(
            Integer triggerMessages,
            Integer keepMessages,
            Integer triggerTokens,
            Integer keepRecentUserMessages) {

        /**
         * 规范化构造：数值缺省时以缺省值补齐。
         *
         * @param triggerMessages        触发压缩的消息条数
         * @param keepMessages           压缩后保留的消息条数
         * @param triggerTokens          触发压缩的 Token 预算；为空表示不限制
         * @param keepRecentUserMessages 保留的最近面向用户消息条数
         */
        public CompactionSpec {
            triggerMessages = triggerMessages == null ? DEFAULT_TRIGGER_MESSAGES : triggerMessages;
            keepMessages = keepMessages == null ? DEFAULT_KEEP_MESSAGES : keepMessages;
            triggerTokens = triggerTokens == null ? null : triggerTokens;
            keepRecentUserMessages = keepRecentUserMessages == null
                    ? DEFAULT_KEEP_RECENT_USER_MESSAGES : keepRecentUserMessages;
        }

        /**
         * 两参数兼容构造 —— 与既有官方格式调用方兼容。
         *
         * @param triggerMessages 触发压缩的消息条数
         * @param keepMessages    压缩后保留的消息条数
         */
        public CompactionSpec(Integer triggerMessages, Integer keepMessages) {
            this(triggerMessages, keepMessages, null, null);
        }

        /** 缺省的触发条数。 */
        public static final int DEFAULT_TRIGGER_MESSAGES = 40;

        /** 缺省的保留条数。 */
        public static final int DEFAULT_KEEP_MESSAGES = 10;

        /** 缺省的面向用户消息保留条数。 */
        public static final int DEFAULT_KEEP_RECENT_USER_MESSAGES = 10;
    }

    /**
     * 规范化构造：列表缺省时视为空列表。
     *
     * @param name          智能体名称
     * @param description   描述
     * @param model         模型标识
     * @param maxIters      最大迭代次数
     * @param tools         工具清单
     * @param skills        技能清单
     * @param workspaceMode 工作区模式
     * @param workspacePath 工作区路径
     * @param compaction    上下文压缩策略
     * @param inlineBody    正文
     */
    public OfficialSpec {
        tools = tools == null ? List.of() : List.copyOf(tools);
        skills = skills == null ? List.of() : List.copyOf(skills);
    }
}