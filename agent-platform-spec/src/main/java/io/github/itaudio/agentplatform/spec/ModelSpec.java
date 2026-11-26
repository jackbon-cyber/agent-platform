package io.github.itaudio.agentplatform.spec;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Map;
import java.util.Set;

/**
 * 模型配置。
 *
 * @param provider 模型供应商标识
 * @param model 模型标识
 * @param parameters 采样参数（键取值见 {@link #KNOWN_SAMPLING_PARAMS}）
 * @param fallbackModel 降级模型标识；为空表示不配置降级模型
 * @param samplingParams 采样参数扩展；为空表示不额外配置
 * @param maxIterations 最大迭代次数；为空表示不限制
 * @param executionTimeout 执行超时（毫秒）；为空表示不限制
 */
public record ModelSpec(
        String provider,
        String model,
        Map<String, Object> parameters,
        String fallbackModel,
        Map<String, Object> samplingParams,
        Integer maxIterations,
        Long executionTimeout) {

    /**
     * 已知采样参数键集合。校验器据此拒绝未知采样参数。
     */
    public static final Set<String> KNOWN_SAMPLING_PARAMS =
            Set.of("temperature", "topP", "maxTokens");

    /**
     * 规范化构造：map 字段缺省时视为空 map。
     */
    @JsonCreator
    public ModelSpec {
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        samplingParams = samplingParams == null ? Map.of() : Map.copyOf(samplingParams);
    }

    /**
     * 兼容仅含三字段的构造方式（无降级模型、不限迭代与超时）。
     *
     * @param provider 模型供应商标识
     * @param model 模型标识
     * @param parameters 采样参数
     */
    public ModelSpec(String provider, String model, Map<String, Object> parameters) {
        this(provider, model, parameters, null, null, null, null);
    }

    /**
     * 规范化：map 字段为 null 时视为空 map。
     *
     * @return 字段齐备的模型配置
     */
    public ModelSpec normalized() {
        return new ModelSpec(
                provider,
                model,
                parameters,
                fallbackModel,
                samplingParams,
                maxIterations,
                executionTimeout);
    }
}
