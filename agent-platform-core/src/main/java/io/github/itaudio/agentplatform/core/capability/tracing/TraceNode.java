package io.github.itaudio.agentplatform.core.capability.tracing;

/**
 * 回放视图中的一个节点 —— 一条链路记录的可读投影。
 *
 * <p><b>用途</b>：运维回放时看到的不应是原始属性表，
 * 而应是「这一步做了什么」的摘要。
 * 不同层级的摘要口径不同：
 * <ul>
 *   <li>智能体调用 —— 智能体标识与回复标识；</li>
 *   <li>模型调用 —— 模型名与输入输出摘要；</li>
 *   <li>工具执行 —— 工具名与参数摘要。</li>
 * </ul>
 */
public record TraceNode(TraceRecord.Kind kind, String summary) {
}
