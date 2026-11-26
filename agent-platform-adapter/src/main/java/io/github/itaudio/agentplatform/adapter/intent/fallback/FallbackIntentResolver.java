package io.github.itaudio.agentplatform.adapter.intent.fallback;

import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import io.github.itaudio.agentplatform.spi.intent.IntentResolution;
import io.github.itaudio.agentplatform.spi.intent.IntentResolverPort;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import java.util.List;
import java.util.Map;

/**
 * 兜底意图解析器 —— 第 4 层的<b>降级实现</b>。
 *
 * <p><b>它是降级实现，不是「测试替身」</b>：
 * spec 要求「每个端口 SHALL 至少提供一个降级实现」，
 * 依赖不可用时平台 SHALL 使用降级实现而非直接失败。
 * 本类承担的正是这一角色 ——
 * 真实意图识别服务不可用时（离线演示、模型故障、规则表未就绪），
 * 意图识别链路仍然跑得通，返回一个<b>确定的兜底结果</b>，
 * 而不是把异常抛给业务方。
 *
 * <p><b>为什么兜底也要返回置信度</b>：
 * 兜底结果的置信度恒为 0 ——
 * 它必须<b>诚实地告诉调用方「我没识别出来」</b>，
 * 否则调用方会把兜底当成正常识别结果继续往下走。
 *
 * <p><b>降级事实必须显式可见</b>：
 * {@link #capability()} 如实声明 {@code degraded = "true"}，
 * 装配期据此知道当前装配的是降级实现，降级因此<b>不静默</b>。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class FallbackIntentResolver implements IntentResolverPort {

    /** 实现标识。 */
    public static final String IMPLEMENTATION_ID = PortImplementationIds.INTENT_RESOLVER_FALLBACK;

    /** 端口标识。 */
    public static final String PORT_ID = IntentResolverPort.PORT_ID;

    /** 兜底结果的置信度 —— 恒为 0，如实表达「未识别」。 */
    public static final double FALLBACK_CONFIDENCE = 0.0d;

    /** 缺失槽位清单 —— 兜底实现不识别槽位，恒为空。 */
    private static final List<String> NO_MISSING_SLOTS = List.of();

    /**
     * 创建兜底意图解析器。
     */
    public FallbackIntentResolver() {
        // 无状态 —— 兜底实现不需要任何配置。
    }

    @Override
    public String id() {
        return IMPLEMENTATION_ID;
    }

    @Override
    public void loadRules() {
        // 兜底实现没有规则表 —— 加载是空操作。
        // 它不是「忘了实现」，而是「本来就没有规则可加载」：
        // 降级实现的价值恰恰在于「什么都不依赖也能给出确定行为」。
    }

    @Override
    public IntentResolution resolve(String utterance) {
        if (utterance == null || utterance.isBlank()) {
            throw new IllegalArgumentException("用户输入不能为空");
        }
        return new IntentResolution(
                IntentResolverPort.Constants.FALLBACK_INTENT,
                FALLBACK_CONFIDENCE,
                Map.of(),
                NO_MISSING_SLOTS,
                true);
    }

    @Override
    public PortCapability capability() {
        return new PortCapability(Map.of(
                DEGRADED, "true",
                SUPPORTS_SLOT_EXTRACTION, "false"));
    }
}
