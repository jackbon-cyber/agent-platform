package io.github.itaudio.agentplatform.adapter.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.model.ModelProviderPort;
import io.github.itaudio.agentplatform.spi.model.ModelRequest;
import io.github.itaudio.agentplatform.spi.model.ModelResponse;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 模型提供方端口的<b>可复用契约测试套件</b> —— 与具体实现无关。
 *
 * <p><b>本类是断言的单一来源</b>：由参数化运行器
 * （{@code ModelProviderContractTest}）把各实现逐个喂进来执行。
 * 新增实现只需加进参数清单，就自动受全部断言约束 ——
 * 这是 spec「同一端口的多个实现通过同一组契约测试」的结构性兑现。
 *
 * <p><b>本套件不校验「具体返回了什么文本」</b>：
 * 不同提供方的输出文本必然不同，断言具体文本等于把契约绑死在某个实现上。
 * 契约能断言的是<b>结构</b>：响应非空、token 用量被如实读出、
 * 能力声明如实、非法入参被拒。
 *
 * <p><b>为什么断言是静态方法而不是 {@code @Test} 方法</b>：
 * JUnit 5 的参数化运行器只对 {@code @ParameterizedTest} 生效，
 * 而同一组断言要对<b>每个</b>实现各跑一遍。
 * 把断言写成静态方法、由参数化运行器逐个调用，
 * 断言既只写一份，又天然按实现维度重复执行。
 *
 * <p><b>为什么传入的是工厂而不是实例</b>：
 * 每条断言都必须拿到<b>干净</b>的实现 ——
 * 「重复调用补全应当互不影响」这类断言只有在无残留状态时才成立。
 * 若多条断言共用一个实例，先前的调用结果会残留到后续断言里，
 * 使契约结果依赖于断言执行顺序 —— 那不是契约，是巧合。
 * 传入工厂让每条断言各自产出一个新实例。
 * <b>本套件与消息总线套件采用同一形态</b>，便于后续实现照此扩展。
 */
public final class ModelProviderContract {

    /** 契约断言使用的模型标识。 */
    public static final String MODEL_KEY = "contract-model";

    /** 契约断言使用的用户提示词。 */
    public static final String USER_PROMPT = "契约测试提示词";

    /**
     * 私有构造 —— 本类是断言套件，不是可实例化的组件。
     */
    private ModelProviderContract() {
    }

    /**
     * 执行全部模型提供方契约断言。
     *
     * @param providerFactory 产出干净实现实例的工厂；不可为 {@code null}
     */
    public static void verify(Supplier<ModelProviderPort> providerFactory) {
        assertThat(providerFactory).as("实现工厂不能为空").isNotNull();
        completionYieldsANonEmptyResponse(providerFactory);
        tokenUsageIsReportedTruthfully(providerFactory);
        capabilityDeclaresProviderAndStreamingSupport(providerFactory);
        providerIdIsConsistentWithTheDeclaredCapability(providerFactory);
        completionWithNullRequestIsRejected(providerFactory);
        completionWithBlankModelKeyIsRejected(providerFactory);
    }

    /**
     * 补全返回非空响应，文本与结束原因齐备。
     *
     * @param providerFactory 实现工厂
     */
    public static void completionYieldsANonEmptyResponse(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        ModelResponse response = provider.complete(contractRequest());

        assertThat(response).isNotNull();
        assertThat(response.text())
                .as("补全必须返回非空文本")
                .isNotBlank();
        assertThat(response.finishReason())
                .as("结束原因必须被如实填出 —— 它决定调用方如何判断输出是否被截断")
                .isNotBlank();
    }

    /**
     * token 用量被如实读出，非零时不得被丢弃。
     *
     * @param providerFactory 实现工厂
     */
    public static void tokenUsageIsReportedTruthfully(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        ModelResponse response = provider.complete(contractRequest());

        assertThat(response.inputTokens())
                .as("输入 token 用量不得为负")
                .isGreaterThanOrEqualTo(0);
        assertThat(response.outputTokens())
                .as("输出 token 用量不得为负")
                .isGreaterThanOrEqualTo(0);
        assertThat(response.totalTokens())
                .as("总用量必须等于输入与输出之和")
                .isEqualTo(response.inputTokens() + response.outputTokens());
    }

    /**
     * 能力声明包含提供方标识与流式支持标记。
     *
     * @param providerFactory 实现工厂
     */
    public static void capabilityDeclaresProviderAndStreamingSupport(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        String providerName = provider.capability()
                .attribute(ModelProviderPort.PROVIDER)
                .orElse(null);
        String streaming = provider.capability()
                .attribute(ModelProviderPort.SUPPORTS_STREAMING)
                .orElse(null);

        assertThat(providerName)
                .as("提供方标识必须被声明 —— 装配期据此记录实际由谁提供服务")
                .isNotBlank();
        assertThat(streaming)
                .as("流式支持标记必须被声明 —— 漏声明会让装配期能力校验形同虚设")
                .isNotNull();
        assertThat(Boolean.parseBoolean(streaming))
                .as("本契约只承载非流式补全 —— 实现不得谎称支持流式")
                .isFalse();
    }

    /**
     * 提供方标识非空白且与能力声明一致。
     *
     * @param providerFactory 实现工厂
     */
    public static void providerIdIsConsistentWithTheDeclaredCapability(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        assertThat(provider.id()).isNotBlank();
        assertThat(provider.capability().attribute(ModelProviderPort.PROVIDER))
                .as("能力声明的提供方标识必须与 id() 一致 —— 不一致会让装配记录失真")
                .contains(provider.id());
    }

    /**
     * 补全空入参被拒绝。
     *
     * @param providerFactory 实现工厂
     */
    public static void completionWithNullRequestIsRejected(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        assertThatThrownBy(() -> provider.complete(null))
                .as("空请求必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 补全空模型标识的请求被拒绝。
     *
     * @param providerFactory 实现工厂
     */
    public static void completionWithBlankModelKeyIsRejected(
            Supplier<ModelProviderPort> providerFactory) {
        ModelProviderPort provider = providerFactory.get();
        assertThatThrownBy(() -> provider.complete(ModelRequest.of("  ", USER_PROMPT)))
                .as("空模型标识必须被拒绝")
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 构造契约断言用的补全请求。
     *
     * @return 补全请求
     */
    public static ModelRequest contractRequest() {
        return new ModelRequest(
                MODEL_KEY,
                "你是一个契约测试用的助手",
                USER_PROMPT,
                List.of(),
                Map.of());
    }
}
