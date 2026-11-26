package io.github.itaudio.agentplatform.spi.orchestration;

import java.util.List;

/**
 * MCP 工具参数校验结果 —— 「参数能不能用、缺什么、多什么」。
 *
 * <p><b>为什么是值对象而不是布尔</b>：
 * 参数校验失败时，调用方要能<b>告诉用户缺了什么</b>，
 * 而不是只得到一个「false」。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param qualifiedName   工具的调用名（带命名空间前缀）；不可为空白
 * @param accepted        校验是否通过
 * @param missingArguments 缺失的必填参数名；缺省时视为空列表
 * @param unexpectedArguments 未被工具接受的参数名；缺省时视为空列表
 */
public record McpArgumentValidation(
        String qualifiedName,
        boolean accepted,
        List<String> missingArguments,
        List<String> unexpectedArguments) {

    /**
     * 规范化构造：校验必填字段并冻结参数名清单。
     *
     * @throws IllegalArgumentException 调用名为空白、
     *         参数名清单含空白项时抛出
     */
    public McpArgumentValidation {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            throw new IllegalArgumentException("MCP 工具调用名不能为空");
        }
        qualifiedName = qualifiedName.trim();
        missingArguments = copyNames(missingArguments, "缺失参数名");
        unexpectedArguments = copyNames(unexpectedArguments, "多余参数名");
    }

    /**
     * 构造一个校验通过的结果。
     *
     * @param qualifiedName 工具的调用名
     * @return 校验结果
     */
    public static McpArgumentValidation accepted(String qualifiedName) {
        return new McpArgumentValidation(qualifiedName, true, List.of(), List.of());
    }

    /**
     * 构造一个校验未通过的结果。
     *
     * @param qualifiedName        工具的调用名
     * @param missingArguments     缺失的必填参数名
     * @param unexpectedArguments 多余的参数名
     * @return 校验结果
     */
    public static McpArgumentValidation rejected(
            String qualifiedName,
            List<String> missingArguments,
            List<String> unexpectedArguments) {
        return new McpArgumentValidation(
                qualifiedName, false, missingArguments, unexpectedArguments);
    }

    /**
     * 复制参数名清单并校验其内容。
     *
     * @param names     原始清单；可为 {@code null}（视为空）
     * @param fieldName 字段名（用于错误消息）
     * @return 不可变清单
     * @throws IllegalArgumentException 含空白项时抛出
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
