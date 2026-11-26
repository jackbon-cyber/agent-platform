package io.github.itaudio.agentplatform.spi.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模型补全响应 —— 第 7 层模型提供方的出参。
 *
 * <p><b>token 用量是响应的一部分，不是日志</b>：用量非零时不得被丢弃 ——
 * 成本计量、限流与配额都依赖它；丢掉之后，
 * 「这次调用花了多少」就变成了无从回答的问题。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现任何模型 SDK 的响应对象类型。
 *
 * @param text             模型输出文本；不可为 {@code null}
 * @param inputTokens      输入 token 用量；不得为负
 * @param outputTokens     输出 token 用量；不得为负
 * @param finishReason     结束原因（如 {@code stop} / {@code length}）；缺省时视为空串
 * @param providerMetadata 供应商元数据；缺省时视为空映射
 */
public record ModelResponse(
        String text,
        int inputTokens,
        int outputTokens,
        String finishReason,
        Map<String, Object> providerMetadata) {

    /**
     * 规范化构造：校验必填字段、补齐可选字段并冻结元数据。
     *
     * @throws IllegalArgumentException 文本为 {@code null} 或 token 用量为负时抛出
     */
    public ModelResponse {
        if (text == null) {
            throw new IllegalArgumentException("模型输出文本不能为空");
        }
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token 用量不得为负数: 输入 " + inputTokens
                    + "，输出 " + outputTokens);
        }
        finishReason = finishReason == null ? "" : finishReason;
        providerMetadata = providerMetadata == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(providerMetadata));
    }

    /**
     * 构造一个不带用量与元数据的响应 —— 供降级实现使用。
     *
     * @param text 模型输出文本；不可为 {@code null}
     * @return 模型补全响应
     * @throws IllegalArgumentException 文本为 {@code null} 时抛出
     */
    public static ModelResponse of(String text) {
        return new ModelResponse(text, 0, 0, "", Map.of());
    }

    /**
     * 返回本次调用的总 token 用量。
     *
     * @return 输入与输出 token 用量之和
     */
    public int totalTokens() {
        return inputTokens + outputTokens;
    }

    /**
     * 读取一项供应商元数据。
     *
     * @param key 元数据键名
     * @return 元数据取值；未设置时返回空
     */
    public java.util.Optional<Object> metadata(String key) {
        if (key == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.ofNullable(providerMetadata.get(key));
    }

    /**
     * 构造一个带附加元数据的新响应。
     *
     * @param extraMetadata 附加元数据；不可为 {@code null}
     * @return 合并后的新响应；原响应不变
     * @throws IllegalArgumentException 参数为 {@code null} 时抛出
     */
    public ModelResponse withMetadata(Map<String, Object> extraMetadata) {
        if (extraMetadata == null) {
            throw new IllegalArgumentException("附加元数据不能为空");
        }
        Map<String, Object> merged = new LinkedHashMap<>(providerMetadata);
        merged.putAll(extraMetadata);
        return new ModelResponse(text, inputTokens, outputTokens, finishReason, merged);
    }
}
