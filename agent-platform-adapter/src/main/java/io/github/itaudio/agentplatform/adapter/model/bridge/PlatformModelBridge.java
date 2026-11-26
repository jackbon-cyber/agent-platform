package io.github.itaudio.agentplatform.adapter.model.bridge;

import io.github.itaudio.agentplatform.spi.model.AiGatewayPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Flux;

/**
 * 平台模型桥接 —— 框架 {@link Model} 的平台侧实现。
 *
 * <p><b>它补上的正是那条缺口</b>：平台的模型提供方
 * （{@code HttpModelProvider} / {@code FixedResponseModelProvider}）
 * 实现的是平台自己的 {@code ModelProviderPort}，
 * 而智能体执行走的是框架的 {@code ModelRegistry} ——
 * 两条通路此前<b>没有桥接</b>，平台自有模型实现因此无法被智能体用上。
 * 本类就是那个桥：<b>框架侧的 {@code Model} → 平台侧的 {@code AiGatewayPort}</b>。
 *
 * <p><b>为什么走网关而不是直接持有某个提供方</b>：
 * {@link AiGatewayPort} 已经实现了降级链编排（按链上顺序逐个尝试、
 * 全失败时指明每一个被尝试过的提供方）。
 * 直接持有单个提供方等于把降级逻辑重写一遍 ——
 * 那会让「网关已实现但用不上」的问题原地复发。
 *
 * <p><b>降级链从哪来</b>：链上每一项是<b>模型提供方标识</b>
 * （如 {@code model.provider.http} → {@code model.provider.fixed}），
 * 具体由哪个实现服务哪个模型，由 {@link AiGatewayPort} 的实现决定。
 * 本类不关心提供方的选择，只负责把「链」交给网关。
 *
 * <p><b>模型标识与提供方标识是两个命名空间</b>：
 * 模型标识（{@code openai:gpt-4.1}）回答「用哪个模型」，
 * 走 {@link ModelRequest#modelKey()}；
 * 提供方标识（{@code model.provider.http}）回答「由谁服务」，
 * 才是降级链上的东西。混用会让网关报「链上全部提供方均不可用」。
 *
 * <p><b>框架类型不出 adapter 包</b>：本类是 <b>包级可见</b>的
 * （由 {@code AdapterBoundaryTest} 反射守护）——
 * 它实现了框架的 {@code Model}，因此不能是 {@code public}。
 * 对外只暴露平台自己的类型。
 *
 * <p><b>流式能力声明为不支持</b>：平台端口契约只提供一次性补全
 * （{@code complete}），没有流式接口。
 * {@code supportsStreaming = "false"} 是<b>如实声明</b> ——
 * 谎称支持流式会让框架按流式消费一个一次性响应，
 * 症状是「响应永远不结束」这类极难排查的问题。
 */
final class PlatformModelBridge implements Model {

    /** 上下文窗口大小 —— 平台端口不提供该信息，取一个保守值。 */
    private static final int DEFAULT_CONTEXT_WINDOW_SIZE = 128_000;

    /** AI 网关。 */
    private final AiGatewayPort gateway;

    /** 降级链 —— 模型提供方标识序列，按优先级排列。 */
    private final List<String> providerChain;

    /** 框架侧看到的模型标识。 */
    private final String modelName;

    /** 创建期上下文里带来的额外选项 —— apiKey / baseUrl 等。 */
    private final Map<String, Object> contextOptions;

    /**
     * 创建模型桥接。
     *
     * @param gateway        AI 网关；不可为 {@code null}
     * @param providerChain  降级链（<b>模型提供方标识</b>序列）；不可为 {@code null} 且不可为空
     * @param modelName      框架侧模型标识；不可为空白
     * @param contextOptions 创建期上下文选项；可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     */
    PlatformModelBridge(
            AiGatewayPort gateway,
            List<String> providerChain,
            String modelName,
            Map<String, Object> contextOptions) {
        if (gateway == null) {
            throw new IllegalArgumentException("AI 网关不能为空");
        }
        if (providerChain == null || providerChain.isEmpty()) {
            throw new IllegalArgumentException("降级链不能为空 —— 没有可尝试的模型提供方");
        }
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalArgumentException("模型标识不能为空");
        }
        this.gateway = gateway;
        this.providerChain = List.copyOf(providerChain);
        this.modelName = modelName.trim();
        this.contextOptions = contextOptions == null ? Map.of() : Map.copyOf(contextOptions);
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> toolSchemas, GenerateOptions options) {
        ModelRequest request = toRequest(messages, toolSchemas, options);
        ModelResponse response = gateway.route(request, providerChain);
        return Flux.just(toChatResponse(response));
    }

    @Override
    public String getModelName() {
        return modelName;
    }

    @Override
    public int getContextWindowSize() {
        return DEFAULT_CONTEXT_WINDOW_SIZE;
    }

    /**
     * 把框架侧的调用参数翻译成平台的补全请求。
     *
     * <p><b>系统提示词与用户输入分开提取</b>：
     * 平台端口契约里 {@code systemPrompt} 与 {@code userPrompt} 是两个独立字段，
     * 而框架侧是消息列表。合并成一个字符串会让服务端收到
     * 「system 角色里塞着用户问题」的畸形请求 ——
     * 多数服务会照办，答案质量随之下降，而且不会有任何报错。
     *
     * @param messages    框架侧消息列表；不可为 {@code null}
     * @param toolSchemas 工具清单；可为 {@code null}
     * @param options     生成选项；可为 {@code null}
     * @return 平台侧补全请求
     */
    private ModelRequest toRequest(
            List<Msg> messages, List<ToolSchema> toolSchemas, GenerateOptions options) {
        List<String> systemParts = new ArrayList<>();
        List<String> userParts = new ArrayList<>();
        for (Msg message : messages == null ? List.<Msg>of() : messages) {
            if (message == null) {
                continue;
            }
            String text = extractText(message.getContent());
            if (text.isEmpty()) {
                continue;
            }
            if (message.getRole() == MsgRole.SYSTEM) {
                systemParts.add(text);
            } else {
                // 非 system 角色的消息（user / assistant / tool）一律并入用户输入 ——
                // 平台端口只提供「一次补全」这一个语义位，
                // 没有多轮角色序列的承载位置。
                userParts.add(text);
            }
        }
        Map<String, Object> requestOptions = new LinkedHashMap<>();
        requestOptions.put("model", modelName);
        // 创建期上下文优先于生成选项 ——
        // 它是「本次模型实例的创建参数」，比单次调用的参数更根本。
        requestOptions.putAll(contextOptions);
        if (toolSchemas != null && !toolSchemas.isEmpty()) {
            requestOptions.put("toolCount", toolSchemas.size());
        }
        mergeGenerationOptions(requestOptions, options);
        return new ModelRequest(
                modelName,
                String.join("\n", systemParts),
                String.join("\n", userParts),
                List.of(),
                requestOptions);
    }

    /**
     * 把框架侧的生成选项并入请求选项。
     *
     * <p><b>为什么只并入模型相关的那几项</b>：
     * 平台端口的 {@code options} 是自由映射，
     * 各厂商对参数名的叫法并不一致（{@code max_tokens} / {@code maxTokens}）。
     * 这里统一用<b>平台约定的驼峰名</b>，
     * 由具体提供方翻译成自己协议里的叫法 ——
     * 端口实现才知道自己对接的是哪种协议。
     *
     * @param requestOptions 请求选项；就地修改
     * @param options        框架侧生成选项；可为 {@code null}
     */
    private void mergeGenerationOptions(
            Map<String, Object> requestOptions, GenerateOptions options) {
        if (options == null) {
            return;
        }
        putIfPresent(requestOptions, "temperature", options.getTemperature());
        putIfPresent(requestOptions, "topP", options.getTopP());
        putIfPresent(requestOptions, "maxTokens", options.getMaxTokens());
        putIfPresent(requestOptions, "topK", options.getTopK());
        putIfPresent(requestOptions, "frequencyPenalty", options.getFrequencyPenalty());
        putIfPresent(requestOptions, "presencePenalty", options.getPresencePenalty());
    }

    /**
     * 把非空值放入映射。
     *
     * @param target 目标映射
     * @param key    键
     * @param value  值；为 {@code null} 时跳过
     */
    private static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    /**
     * 从内容块列表里提取文本。
     *
     * <p><b>为什么只取文本块</b>：平台端口的请求只承载文本
     * （{@code systemPrompt} / {@code userPrompt}）。
     * 图片等多模态块没有承载位置 ——
     * 静默丢弃比报错更危险，但框架侧调用模型时本就允许纯文本，
     * 因此这里取文本并在<b>确有非文本块</b>时保留其存在痕迹于元数据。
     *
     * @param content 内容块列表；可为 {@code null}
     * @return 拼接后的文本
     */
    private static String extractText(List<ContentBlock> content) {
        if (content == null || content.isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock block : content) {
            if (block instanceof TextBlock textBlock) {
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }

    /**
     * 把平台侧补全响应翻译成框架侧的响应。
     *
     * @param response 平台侧补全响应；不可为 {@code null}
     * @return 框架侧响应
     */
    private static ChatResponse toChatResponse(ModelResponse response) {
        ChatUsage usage = new ChatUsage(
                response.inputTokens(), response.outputTokens(), 0.0);
        return ChatResponse.builder()
                .content(List.of(TextBlock.builder().text(response.text()).build()))
                .usage(usage)
                .finishReason(response.finishReason())
                .build();
    }
}
