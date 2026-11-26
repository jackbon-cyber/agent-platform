package io.github.itaudio.agentplatform.spi.orchestration;

import java.util.Map;

/**
 * 技能执行结果 —— 「执行了吗、产出是什么、是不是超时」。
 *
 * <p><b>为什么「是否超时」是结果的一部分而不是异常</b>：
 * 超时是<b>可预期的业务结果</b>（技能太慢），
 * 与「执行失败」不是一回事 ——
 * 调用方对二者的处置往往不同（超时可重试或降级，失败通常要报故障）。
 * 混在异常里就得分支解析异常消息才能区分。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param skillCompositeId 技能复合标识；不可为空白
 * @param output           技能产出文本；可为空串
 * @param timedOut         是否因超时而结束
 * @param metadata         附加元数据；缺省时视为空映射
 */
public record SkillExecutionResult(
        String skillCompositeId,
        String output,
        boolean timedOut,
        Map<String, Object> metadata) {

    /**
     * 规范化构造：校验必填字段并冻结元数据映射。
     *
     * @throws IllegalArgumentException 技能标识为空白或元数据含空键空值时抛出
     */
    public SkillExecutionResult {
        if (skillCompositeId == null || skillCompositeId.isBlank()) {
            throw new IllegalArgumentException("技能执行结果的技能标识不能为空");
        }
        if (metadata != null) {
            for (Map.Entry<String, Object> entry : metadata.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("执行结果元数据的键名不能为空");
                }
                if (entry.getValue() == null) {
                    throw new IllegalArgumentException("执行结果元数据的取值不能为空: " + entry.getKey());
                }
            }
        }
        skillCompositeId = skillCompositeId.trim();
        output = output == null ? "" : output;
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    /**
     * 构造一个正常完成的结果。
     *
     * @param skillCompositeId 技能复合标识
     * @param output           技能产出文本
     * @return 执行结果
     */
    public static SkillExecutionResult completed(String skillCompositeId, String output) {
        return new SkillExecutionResult(skillCompositeId, output, false, Map.of());
    }

    /**
     * 构造一个超时的结果。
     *
     * @param skillCompositeId 技能复合标识
     * @return 执行结果
     */
    public static SkillExecutionResult timedOut(String skillCompositeId) {
        return new SkillExecutionResult(skillCompositeId, "", true, Map.of());
    }
}
