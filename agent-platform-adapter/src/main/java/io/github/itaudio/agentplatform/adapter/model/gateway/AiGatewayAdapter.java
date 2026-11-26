package io.github.itaudio.agentplatform.adapter.model.gateway;

import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * AI 网关实现 —— 按降级链编排模型提供方。
 *
 * <p><b>网关不认识任何厂商</b>：
 * 它持有的是 {@link ModelProviderPort} 列表，
 * 降级链是「提供方标识的列表」，
 * 两者通过标识在装配期绑定 ——
 * 因此新增一个提供方不需要改任何调度代码，
 * 网关里也不存在 {@code if (provider == X)} 这类厂商分支。
 *
 * <p><b>两条切换路径都要真正走通</b>：
 * 提供方 {@link ModelProviderPort#available()} 为 {@code false}
 * 与「可用但调用抛异常」，都必须切到链上下一个。
 * 只处理前者的实现，在真实环境里遇到「服务半死不活」时
 * 会把异常原样抛给业务方，降级链形同虚设。
 *
 * <p><b>失败消息必须列出全部尝试过的提供方</b>：
 * 只报最后一个，排障者会误判为「只有那一个有问题」，
 * 而实际上链上多个都不可用 —— 被跳过的那些才是真正的修复线索。
 *
 * <p><b>零第三方依赖</b>：只用 JDK 类型与 spi 契约。
 */
public final class AiGatewayAdapter implements AiGatewayPort {

    /** 提供方标识 → 提供方实例。 */
    private final Map<String, ModelProviderPort> providersById = new LinkedHashMap<>();

    /** 切换事件记录器 —— 降级事实不得静默。 */
    private final Consumer<FallbackEvent> eventRecorder;

    /**
     * 创建 AI 网关。
     *
     * @param providers 模型提供方实例；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public AiGatewayAdapter(List<ModelProviderPort> providers) {
        this(providers, event -> { });
    }

    /**
     * 创建 AI 网关并指定切换事件记录器。
     *
     * @param providers    模型提供方实例；不可为 {@code null}
     * @param eventRecorder 切换事件记录器；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    public AiGatewayAdapter(
            List<ModelProviderPort> providers, Consumer<FallbackEvent> eventRecorder) {
        if (providers == null) {
            throw new IllegalArgumentException("模型提供方清单不能为空");
        }
        if (eventRecorder == null) {
            throw new IllegalArgumentException("切换事件记录器不能为空");
        }
        for (ModelProviderPort provider : providers) {
            if (provider == null) {
                throw new IllegalArgumentException("模型提供方清单不得含空元素");
            }
            // 重复标识必须<b>大声失败</b>而不是静默覆盖 ——
            // 覆盖会让后一个提供方顶替前一个，
            // 而降级链里引用的仍是同一个标识，
            // 于是「配置里写了谁」与「实际跑了谁」对不上号，
            // 排障时无从下手。实现标识全局唯一是注册表的前提。
            if (providersById.containsKey(provider.id())) {
                throw new IllegalArgumentException(
                        "模型提供方标识重复: " + provider.id() + " —— 实现标识必须全局唯一");
            }
            providersById.put(provider.id(), provider);
        }
        this.eventRecorder = eventRecorder;
    }

    @Override
    public ModelResponse route(ModelRequest request, List<String> fallbackChain) {
        if (request == null) {
            throw new IllegalArgumentException("补全请求不能为空");
        }
        if (fallbackChain == null) {
            throw new IllegalArgumentException("降级链不能为空");
        }
        if (fallbackChain.isEmpty()) {
            throw new AiGatewayException(
                    "AI 网关路由失败: 降级链为空 —— 没有可尝试的模型提供方");
        }
        List<String> attempted = new ArrayList<>(fallbackChain.size());
        List<String> failureReasons = new ArrayList<>(fallbackChain.size());
        for (int index = 0; index < fallbackChain.size(); index++) {
            String providerId = fallbackChain.get(index);
            attempted.add(providerId);
            ModelProviderPort provider = providersById.get(providerId);
            if (provider == null) {
                failureReasons.add(providerId + ": 未注册任何模型提供方");
                continue;
            }
            if (!provider.available()) {
                failureReasons.add(providerId + ": 提供方当前不可用");
                recordFallback(providerId, fallbackChain, index, providerId + ": 提供方当前不可用");
                continue;
            }
            try {
                return provider.complete(request);
            } catch (RuntimeException exception) {
                String reason = providerId + ": 调用失败 - " + describe(exception);
                failureReasons.add(reason);
                recordFallback(providerId, fallbackChain, index, reason);
            }
        }
        throw new AiGatewayException(
                "AI 网关路由失败: 链上全部模型提供方均不可用。已尝试: "
                        + String.join(", ", attempted) + "。各自原因: "
                        + String.join("; ", failureReasons));
    }

    /**
     * 返回已注册的模型提供方标识集合。
     *
     * @return 提供方标识集合
     */
    public java.util.Set<String> registeredProviderIds() {
        return java.util.Set.copyOf(providersById.keySet());
    }

    /**
     * 记录一次切换事件。
     *
     * <p><b>为什么只在「切换」时记录</b>：
     * 记录器承担的是「降级事实可被追溯」的职责 ——
     * 每次调用都记录会让噪声淹没真正的事件。
     *
     * @param failedProviderId 失败或不可用的提供方标识
     * @param fallbackChain     完整降级链
     * @param failedIndex       失败提供方在链上的位置
     * @param reason            失败原因
     */
    private void recordFallback(
            String failedProviderId, List<String> fallbackChain, int failedIndex, String reason) {
        String nextProviderId = failedIndex + 1 < fallbackChain.size()
                ? fallbackChain.get(failedIndex + 1)
                : "";
        eventRecorder.accept(new FallbackEvent(
                failedProviderId, nextProviderId, reason, List.copyOf(fallbackChain)));
    }

    /**
     * 描述一个失败异常 —— 优先取其消息，缺失时取类型名。
     *
     * @param exception 失败异常
     * @return 可读的失败描述
     */
    private static String describe(RuntimeException exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return message;
    }

    /**
     * 降级切换事件 —— 一次「因某提供方不可用而切换」的留痕。
     *
     * <p><b>为什么留痕是网关的职责</b>：
     * 「降级发生了」这件事若只体现在日志里，
     * 就无法被装配快照与运行期指标读到；
     * 做成可订阅的事件，调用方（平台装配层）才能把它记进降级事实。
     *
     * @param fromProviderId 失败或不可用的提供方标识
     * @param toProviderId   切换到的下一个提供方标识；链尾失败时为空串
     * @param reason         切换原因
     * @param attemptedChain 本次尝试的降级链快照
     */
    public record FallbackEvent(
            String fromProviderId,
            String toProviderId,
            String reason,
            List<String> attemptedChain) {

        /**
         * 规范化构造：冻结降级链快照。
         */
        public FallbackEvent {
            attemptedChain = attemptedChain == null ? List.of() : List.copyOf(attemptedChain);
        }
    }
}
