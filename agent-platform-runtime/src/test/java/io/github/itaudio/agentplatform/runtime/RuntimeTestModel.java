package io.github.itaudio.agentplatform.runtime;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.ToolSchema;
import java.util.List;
import reactor.core.publisher.Flux;

/**
 * 测试用的模型替身。
 *
 * <p>框架在装配期就要解析模型标识（{@code HarnessAgent.Builder.model(String)}
 * 会即时解析），而真实模型需要 API Key 与网络 ——
 * 测试环境二者皆无。因此这里注册一个<b>只存在于测试期</b>的命名模型，
 * 让装配流程可以真正跑到框架侧而不依赖外部服务。
 *
 * <p><b>位置说明</b>：本类位于 runtime 的<b>测试</b>源码中 ——
 * 框架类型不得出现在 runtime 的<b>主</b>源码中。
 */
final class RuntimeTestModel implements Model {

    /**
     * 注册到 {@link ModelRegistry} 的模型标识。
     *
     * <p>带厂商前缀 —— 平台装配时会把 {@code model.provider}
     * 补成模型标识的前缀（框架按 {@code <厂商>:.+} 匹配厂商提供方），
     * 替身必须以<b>同样的形态</b>注册，否则测试里的标识形态
     * 与生产真实走的路径不一致。
     */
    static final String MODEL_NAME = "openai:gpt-4o";

    /**
     * 把本模型注册到框架的模型注册表。
     *
     * @return 本模型
     */
    static RuntimeTestModel register() {
        RuntimeTestModel model = new RuntimeTestModel();
        ModelRegistry.register(MODEL_NAME, model);
        return model;
    }

    @Override
    public Flux<ChatResponse> stream(
            List<Msg> messages, List<ToolSchema> toolSchemas, GenerateOptions options) {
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
