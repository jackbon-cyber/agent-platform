package io.github.itaudio.agentplatform.adapter.model.fixed;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 固定响应模型提供方 —— 模型层的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「测试替身」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 真实模型服务不可用时（离线演示、模型服务故障、联调环境无凭据），
 * 调用链路仍然跑得通，返回一个<b>确定的</b>响应而不是把异常抛给业务方。
 *
 * <p><b>为什么固定响应比抛异常更有用</b>：
 * 降级实现的目的是「服务继续可用」，不是「换个方式失败」。
 * 抛异常的话，调用方拿到的仍是失败 —— 降级就只是换了个错误来源。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"} 与
 * {@code supportsStreaming = "false"} ——
 * 装配期据此知道当前装配的是降级实现，降级因此<b>不静默</b>。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FixedResponseModelProvider implements ModelProviderPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.MODEL_PROVIDER_FIXED;

    /** 端口标识。 */
    public static final String PORT_ID = "model.provider";

    /** 默认响应文本。 */
    public static final String DEFAULT_RESPONSE_TEXT = "模型服务当前不可用，已返回降级响应";

    /** 默认结束原因 —— 降级响应不是自然结束，标记出来以免被误认为正常输出。 */
    public static final String DEFAULT_FINISH_REASON = "degraded";

    /** 响应文本。 */
    private final String responseText;

    /** 结束原因。 */
    private final String finishReason;

    /**
     * 以默认响应文本创建。
     */
    public FixedResponseModelProvider() {
        this(DEFAULT_RESPONSE_TEXT, DEFAULT_FINISH_REASON);
    }

    /**
     * 以指定响应文本创建。
     *
     * @param responseText 响应文本；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FixedResponseModelProvider(String responseText) {
        this(responseText, DEFAULT_FINISH_REASON);
    }

    /**
     * 以指定响应文本与结束原因创建。
     *
     * @param responseText 响应文本；不可为空白
     * @param finishReason 结束原因；不可为空白
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public FixedResponseModelProvider(String responseText, String finishReason) {
        if (responseText == null || responseText.isBlank()) {
            throw new IllegalArgumentException("降级响应文本不能为空");
        }
        if (finishReason == null || finishReason.isBlank()) {
            throw new IllegalArgumentException("降级响应结束原因不能为空");
        }
        this.responseText = responseText;
        this.finishReason = finishReason;
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public boolean available() {
        // 降级实现永远可用 ——
        // 它的存在意义就是「真实依赖不可用时兜底」，
        // 若它自己也声称不可用，降级链就断了。
        return true;
    }

    @Override
    public ModelResponse complete(ModelRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("补全请求不能为空");
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("degraded", "true");
        metadata.put("modelKey", request.modelKey());
        // token 用量恒为 0 —— 降级响应没有经过真实模型推理，
        // 报一个虚构的用量会让成本计量失真。
        return new ModelResponse(responseText, 0, 0, finishReason, metadata);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                PROVIDER, id(),
                DEGRADED, "true",
                SUPPORTS_STREAMING, "false"));
    }
}
