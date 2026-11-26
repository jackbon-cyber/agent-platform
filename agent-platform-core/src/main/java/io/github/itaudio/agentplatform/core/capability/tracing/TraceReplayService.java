package io.github.itaudio.agentplatform.core.capability.tracing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 会话级链路回放服务。
 *
 * <p><b>用途</b>：把落盘的链路记录还原为「一次交互的完整过程」，
 * 使运维能够回答「智能体为什么这么回答」。
 *
 * <p><b>回放内容</b>（对应可观测性规格「回放数据包含执行细节」）：
 * 每次模型调用（模型名 + 输入输出摘要）与每次工具执行（工具名 + 参数摘要）。
 *
 * <p><b>与框架 span 的关系</b>：框架的 OTel 中间件产出的是带完整父子关系
 * 的真实 span（供聚合分析与生产环境导出）；
 * 本服务回放的是<b>平台侧的投影</b>（供会话级离线排障）。
 * 两者互补，不互相替代。
 */
public final class TraceReplayService {

    /** 链路数据来源。 */
    private final JsonlTraceWriter writer;

    /**
     * 以给定的链路数据来源创建。
     *
     * @param writer 链路数据来源
     * @throws IllegalArgumentException 来源为 {@code null} 时抛出
     */
    public TraceReplayService(JsonlTraceWriter writer) {
        if (writer == null) {
            throw new IllegalArgumentException("链路数据来源不能为空");
        }
        this.writer = writer;
    }

    /**
     * 回放指定会话的链路。
     *
     * @param sessionId 会话标识
     * @return 按发生顺序排列的链路节点；会话无数据时返回空列表
     * @throws IllegalArgumentException 会话标识为空白时抛出
     */
    public List<TraceNode> replay(String sessionId) {
        List<TraceRecord> records = writer.readBySession(sessionId);
        List<TraceNode> nodes = new ArrayList<>(records.size());
        for (TraceRecord record : records) {
            nodes.add(new TraceNode(record.kind(), summarize(record)));
        }
        return nodes;
    }

    /**
     * 把一条链路记录归纳为一句可读摘要。
     *
     * @param record 链路记录
     * @return 摘要
     */
    private static String summarize(TraceRecord record) {
        Map<String, Object> attributes = record.attributes();
        return switch (record.kind()) {
            case AGENT_CALL -> "智能体调用 "
                    + text(attributes, "agentId", "未命名智能体")
                    + "，回复 " + text(attributes, "replyId", "未命名回复");
            case MODEL_CALL -> "模型调用 "
                    + text(attributes, "model", "未知模型")
                    + "，输入 " + text(attributes, "inputSummary", "（无摘要）")
                    + "，输出 " + text(attributes, "outputSummary", "（无摘要）");
            case TOOL_EXECUTION -> "工具执行 "
                    + text(attributes, "toolName", "未命名工具")
                    + "，参数 " + text(attributes, "parameterSummary", "（无摘要）");
        };
    }

    /**
     * 读取一个属性并转成文本。
     *
     * @param attributes 属性映射
     * @param key       属性名
     * @param defaultValue 缺省值
     * @return 属性文本
     */
    private static String text(Map<String, Object> attributes, String key, String defaultValue) {
        Object value = attributes.get(key);
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? defaultValue : text;
    }
}
