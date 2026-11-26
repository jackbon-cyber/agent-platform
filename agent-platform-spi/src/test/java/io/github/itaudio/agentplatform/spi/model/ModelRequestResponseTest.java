package io.github.itaudio.agentplatform.spi.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 模型请求与响应值对象的语义守护。
 *
 * <p><b>本类守护的是「token 用量是响应的一部分，不是日志」这一决定</b>：
 * 用量非零时不得被丢弃为 0 —— 成本计量、限流与配额都依赖它。
 * 同时守护「缺省字段被补齐为空集合」——
 * 调用方不应为每个可选字段写判空。
 */
class ModelRequestResponseTest {

    @Test
    @DisplayName("模型 响应的 token 用量被保留，且总用量为输入与输出之和")
    void tokenUsageIsPreservedOnTheResponse() {
        ModelResponse response = new ModelResponse("回答", 23, 9, "stop", Map.of());

        assertThat(response.inputTokens()).isEqualTo(23);
        assertThat(response.outputTokens()).isEqualTo(9);
        assertThat(response.totalTokens()).isEqualTo(32);
    }

    @Test
    @DisplayName("模型 负的 token 用量在构造时被拒绝")
    void negativeTokenUsageIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new ModelResponse("回答", -1, 0, "stop", Map.of()))
                .as("负的用量是解析错误 —— 必须在构造时就被拒")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模型 空响应文本在构造时被拒绝")
    void aNullResponseTextIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new ModelResponse(null, 0, 0, "stop", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模型 响应缺省构造补齐结束原因与元数据，调用方无需判空")
    void responseDefaultsOptionalFieldsToEmptyValues() {
        ModelResponse response = new ModelResponse("回答", 0, 0, null, null);

        assertThat(response.finishReason()).isEmpty();
        assertThat(response.providerMetadata()).isEmpty();
    }

    @Test
    @DisplayName("模型 响应元数据可按键读取，附加元数据不改动原响应")
    void responseMetadataIsReadableAndMergeable() {
        ModelResponse response = ModelResponse.of("回答");

        ModelResponse enriched = response.withMetadata(Map.of("model", "gpt-x"));

        assertThat(enriched.metadata("model")).contains("gpt-x");
        assertThat(response.metadata("model"))
                .as("附加元数据不得改动原响应 —— 值对象应保持不可变")
                .isEmpty();
    }

    @Test
    @DisplayName("模型 空模型标识的请求在构造时被拒绝")
    void aBlankModelKeyIsRejectedAtConstruction() {
        assertThatThrownBy(() -> ModelRequest.of("  ", "用户提示"))
                .as("模型标识决定本次调用由哪个模型应答 —— 空标识必须被拒")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模型 空用户提示词的请求在构造时被拒绝")
    void aNullUserPromptIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new ModelRequest("model", "系统提示", null, List.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("模型 请求缺省构造补齐系统提示词、工具名与选项，调用方无需判空")
    void requestDefaultsOptionalFieldsToEmptyValues() {
        ModelRequest request = new ModelRequest("model", null, "用户提示", null, null);

        assertThat(request.systemPrompt()).isEmpty();
        assertThat(request.toolNames()).isEmpty();
        assertThat(request.options()).isEmpty();
    }

    @Test
    @DisplayName("模型 请求选项可按键读取，附加选项不改动原请求")
    void requestOptionsAreReadableAndMergeable() {
        ModelRequest request = ModelRequest.of("model", "用户提示");

        ModelRequest enriched = request.withOptions(Map.of("temperature", 0.2));

        assertThat(enriched.option("temperature")).contains(0.2);
        assertThat(request.option("temperature"))
                .as("附加选项不得改动原请求 —— 值对象应保持不可变")
                .isEmpty();
    }

    @Test
    @DisplayName("模型 请求选项集对外不可变 —— 调用方无法篡改已构造请求的选项")
    void requestOptionsAreImmutable() {
        ModelRequest request = ModelRequest.of("model", "用户提示");

        assertThatThrownBy(() -> request.options().put("temperature", 0.2))
                .as("选项集必须不可变，否则并发调用之间会互相污染")
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("模型 请求选项集保持插入顺序 —— 协议序列化顺序稳定")
    void requestOptionsPreserveInsertionOrder() {
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("first", 1);
        options.put("second", 2);

        ModelRequest request = new ModelRequest("model", "", "用户提示", List.of(), options);

        assertThat(List.copyOf(request.options().keySet()))
                .containsExactly("first", "second");
    }
}
