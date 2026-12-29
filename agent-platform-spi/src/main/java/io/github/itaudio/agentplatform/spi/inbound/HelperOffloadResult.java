package io.github.itaudio.agentplatform.spi.inbound;

import java.util.Map;

/**
 * Helper 上下文卸载结果 —— 主上下文只保留短报告与文件引用。
 *
 * <p><b>为什么是「摘要 + 引用」而不是全文</b>：
 * 网页浏览、截图审阅与代码修改会产生大量工具输出和图片，
 * 若原样回到主 Agent，主上下文会在几个 Turn 内膨胀到无法通过缓存窗口；
 * 因此 Helper 只回传简短结论，大载荷留在沙箱文件中，由主 Agent 按需取用。
 *
 * <p><b>截断不是卸载</b>：截断会静默丢掉原始内容；
 * 卸载把完整内容落到可定位的文件路径，主上下文拿到的是能回溯的指针。
 *
 * <p><b>零技术栈</b>：仅使用 JDK 类型。
 *
 * @param subAgentName Helper 子智能体名称
 * @param summary      回传给主上下文的简短结论；不可为 {@code null}
 * @param payloadRefs  外置载荷引用列表（文件路径或制品标识）；不可为 {@code null}
 * @param timedOut     是否超时结束
 * @param metadata     附加归因信息（模型版本、提示词版本等）；不可为 {@code null}
 */
public record HelperOffloadResult(
        String subAgentName,
        String summary,
        Map<String, String> payloadRefs,
        boolean timedOut,
        Map<String, String> metadata) {

    /** 载荷引用的元数据键：沙箱隔离标识。 */
    public static final String PAYLOAD_SANDBOX_KEY = "sandboxKey";

    /** 载荷引用的元数据键：文件路径。 */
    public static final String PAYLOAD_FILE_PATH = "filePath";

    /**
     * 规范化构造：校验必填字段并冻结映射。
     *
     * @throws IllegalArgumentException 必填字段为空或映射含空键空值时抛出
     */
    public HelperOffloadResult {
        if (subAgentName == null || subAgentName.isBlank()) {
            throw new IllegalArgumentException("Helper 名称不能为空");
        }
        if (summary == null) {
            throw new IllegalArgumentException("Helper 简短结论不能为空（无结论请用空字符串）");
        }
        payloadRefs = payloadRefs == null ? Map.of() : Map.copyOf(payloadRefs);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    /**
     * 返回主上下文应看到的紧凑文本 —— 仅含结论与引用，不含原始载荷。
     *
     * @return 主上下文可见文本
     */
    public String mainContextText() {
        StringBuilder text = new StringBuilder(summary);
        for (Map.Entry<String, String> ref : payloadRefs.entrySet()) {
            text.append("\n[外置载荷] ").append(ref.getKey()).append('=').append(ref.getValue());
        }
        return text.toString();
    }
}
