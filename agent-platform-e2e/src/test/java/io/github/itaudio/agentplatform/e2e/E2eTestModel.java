package io.github.itaudio.agentplatform.e2e;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import reactor.core.publisher.Flux;

/**
 * 测试用的模型替身 —— §10 端到端验证的装配前提。
 *
 * <p><b>为什么必须注册一个模型</b>：
 * 框架在<b>装配期</b>就会解析模型标识
 * （{@code HarnessAgent.Builder.model(String)} 即时解析），
 * 而真实模型需要 API Key 与网络 —— 测试环境二者皆无。
 * 不注册就会在装配期抛「模型未找到」，让端到端链路根本跑不到发布与调用。
 *
 * <p><b>为什么不能直接用 core 的测试模型</b>：
 * core 的 {@code TestModel} 位于 core 的<b>测试</b>源码集，
 * 不会随制品发布 —— e2e 模块拿不到它。
 * 因此 e2e 自带一份等价的替身。
 *
 * <p><b>位置说明</b>：本类位于 e2e 的<b>测试</b>源码中 ——
 * 框架类型不得出现在任何<b>主</b>源码中。
 */
final class E2eTestModel implements Model {

    /**
     * 注册到框架模型注册表的模型标识。
     *
     * <p>带厂商前缀 —— 平台装配时会把 {@code model.provider} 补成前缀
     * （框架按 {@code <厂商>:.+} 匹配厂商提供方），
     * 替身必须以<b>同样的形态</b>注册，否则端到端链路验证的不是生产真实走的那条路径。
     */
    static final String MODEL_NAME = "openai:e2e-test-model";

    /**
     * 把本模型注册到框架的模型注册表。
     *
     * @return 本模型
     */
    static E2eTestModel register() {
        E2eTestModel model = new E2eTestModel();
        ModelRegistry.register(MODEL_NAME, model);
        return model;
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> toolSchemas, GenerateOptions options) {
        // 测试不真的调模型 —— §10 验证的是「装配 → 发布 → 调用」这条链路，
        // 不是模型推理质量。调用结果由平台的调用端口产出。
        return Flux.empty();
    }

    @Override
    public String getModelName() {
        return MODEL_NAME;
    }

    @Override
    public int getContextWindowSize() {
        return 128_000;
    }
}
