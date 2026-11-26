package io.github.itaudio.agentplatform.spi.orchestration;

import java.util.List;

/**
 * 技能参数绑定结果 —— 「哪些参数绑上了、哪些还缺」。
 *
 * <p><b>为什么缺失参数是清单而不是一个布尔</b>：
 * 调用方要据此向用户追问，
 * 而追问必须知道<b>缺的是哪几个</b> ——
 * 「参数不完整」这句话没法拿去追问。
 *
 * <p><b>为什么绑定成功与缺失可以并存</b>：
 * 部分绑定成功是有用信息：
 * 调用方可以告知用户「已收到 A，还缺 B」，
 * 而不是从头再来。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param skillCompositeId 技能复合标识；不可为空白
 * @param boundArguments   已绑定的参数名；缺省时视为空列表
 * @param missingArguments 缺失的参数名；缺省时视为空列表
 */
public record SkillArgumentBinding(
        String skillCompositeId,
        List<String> boundArguments,
        List<String> missingArguments) {

    /**
     * 规范化构造：校验必填字段并冻结参数名清单。
     *
     * @throws IllegalArgumentException 技能标识为空白、
     *         参数名清单含空元素或空白项时抛出
     */
    public SkillArgumentBinding {
        skillCompositeId = requireText(skillCompositeId, "技能复合标识");
        boundArguments = copyNames(boundArguments, "已绑定参数名");
        missingArguments = copyNames(missingArguments, "缺失参数名");
    }

    /**
     * 构造一个「全部参数齐备」的绑定结果。
     *
     * @param skillCompositeId 技能复合标识
     * @param boundArguments   已绑定的参数名
     * @return 绑定结果
     */
    public static SkillArgumentBinding complete(
            String skillCompositeId, List<String> boundArguments) {
        return new SkillArgumentBinding(skillCompositeId, boundArguments, List.of());
    }

    /**
     * 判断绑定是否完整 —— 没有缺失参数。
     *
     * @return 绑定完整返回 {@code true}
     */
    public boolean isComplete() {
        return missingArguments.isEmpty();
    }

    /**
     * 校验并返回非空文本。
     *
     * @param value     原始值
     * @param fieldName 字段名（用于错误消息）
     * @return 去首尾空白后的文本
     * @throws IllegalArgumentException 值为 {@code null} 或空白时抛出
     */
    private static String requireText(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + "不能为空");
        }
        return value.trim();
    }

    /**
     * 复制参数名清单并校验其内容。
     *
     * @param names     原始清单；可为 {@code null}（视为空）
     * @param fieldName 字段名（用于错误消息）
     * @return 不可变清单
     * @throws IllegalArgumentException 含 {@code null} 或空白项时抛出
     */
    private static List<String> copyNames(List<String> names, String fieldName) {
        if (names == null || names.isEmpty()) {
            return List.of();
        }
        return names.stream()
                .map(name -> {
                    if (name == null || name.isBlank()) {
                        throw new IllegalArgumentException(fieldName + "不能含空白项");
                    }
                    return name.trim();
                })
                .toList();
    }
}
