package io.github.itaudio.agentplatform.adapter;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.publisher.Flux;

/**
 * 测试用的模型替身 —— 让框架装配与调用在无 API Key、无网络的环境下真正跑通。
 *
 * <p><b>为什么必须注册一个模型</b>：框架在<b>装配期</b>就会解析模型标识
 * （{@code HarnessAgent.Builder.model(String)} 即时解析），
 * 而真实模型需要 API Key 与网络 —— 测试环境二者皆无。
 * 不注册就会在装配期抛「模型未找到」，让调用链路根本跑不到执行阶段。
 *
 * <p><b>位置说明</b>：本类位于 adapter 的<b>测试</b>源码中 ——
 * 框架类型不得出现在任何<b>主</b>源码中。
 */
final class InvocationTestModel implements Model {

    /** 注册到框架模型注册表的模型标识。 */
    static final String MODEL_NAME = "invocation-test-model";

    /** 替身产出的固定响应文本。 */
    static final String RESPONSE_TEXT = "模型回应";

    /** 记录被调用的次数 —— 用于断言「调用确实发生了」。 */
    private final AtomicInteger callCount = new AtomicInteger();

    /** 记录收到过的全部消息文本 —— 用于断言输入确实送达。 */
    private final List<String> receivedMessages = new CopyOnWriteArrayList<>();

    /** 被调用时要抛出的异常；为 {@code null} 时正常返回响应。 */
    private volatile RuntimeException failure;

    /**
     * 把本模型注册到框架的模型注册表。
     *
     * @return 本模型
     */
    static InvocationTestModel register() {
        InvocationTestModel model = new InvocationTestModel();
        ModelRegistry.register(MODEL_NAME, model);
        return model;
    }

    /**
     * 让本模型在被调用时抛出异常 —— 用于验证「调用期异常」的失败归因。
     *
     * @param failure 要抛出的异常；{@code null} 表示恢复正常
     */
    void failWith(RuntimeException failure) {
        this.failure = failure;
    }

    /**
     * 返回被调用次数。
     *
     * @return 调用次数
     */
    int callCount() {
        return callCount.get();
    }

    /**
     * 判断是否收到过含指定文本的消息。
     *
     * <p><b>为什么记录全部消息而不是「最后一条」</b>：框架的 ReAct 循环
     * 会把系统提示词（含记忆摘要）拼在消息历史里，最后一条未必是用户输入；
     * 且框架在调用结束后会<b>自动触发记忆归并</b>，那次调用用的是另一套提示词。
     * 因此「某次调用收到过该输入」才是准确且不受干扰的断言。
     *
     * @param text 待查找的文本
     * @return 是否收到过
     */
    boolean received(String text) {
        for (String messages : receivedMessages) {
            if (messages.contains(text)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> toolSchemas, GenerateOptions options) {
        callCount.incrementAndGet();
        StringBuilder builder = new StringBuilder();
        for (Msg message : messages) {
            builder.append(message.getTextContent()).append('\n');
        }
        receivedMessages.add(builder.toString());
        if (failure != null) {
            throw failure;
        }
        ChatResponse response = ChatResponse.builder()
                .id("test-response")
                .content(List.of(TextBlock.builder().text(RESPONSE_TEXT).build()))
                .build();
        return Flux.just(response);
    }

    @Override
    public String getModelName() {
        return MODEL_NAME;
    }
}
