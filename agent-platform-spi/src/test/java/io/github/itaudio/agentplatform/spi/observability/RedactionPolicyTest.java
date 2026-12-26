package io.github.itaudio.agentplatform.spi.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 脱敏策略的守卫。
 *
 * <p>守的是「默认不泄露」：默认路径下原文绝不能出现。
 * 这条断言比任何功能断言都重要 —— 泄露一旦发生就无法撤回。
 */
class RedactionPolicyTest {

    @Test
    @DisplayName("默认不记录原文")
    void defaultDoesNotRecordRaw() {
        String prompt = "请帮我总结这份合同，甲方是张三，联系邮箱 zhangsan@example.com";

        String recorded = RedactionPolicy.defaults().forText(prompt);

        assertThat(RedactionPolicy.defaults().recordsRaw()).isFalse();
        assertThat(recorded).doesNotContain("zhangsan@example.com");
        assertThat(recorded).contains(RedactionPolicy.MASK);
    }

    @Test
    @DisplayName("显式开启才记录原文，且带标记")
    void rawOnlyWhenExplicit() {
        String prompt = "简短提示词";

        String recorded = RedactionPolicy.recordingRaw().forText(prompt);

        assertThat(RedactionPolicy.recordingRaw().recordsRaw()).isTrue();
        assertThat(recorded).startsWith(RedactionPolicy.RAW_MARKER);
        assertThat(recorded).contains(prompt);
    }

    @Test
    @DisplayName("敏感字段整体遮蔽，非敏感字段保留")
    void sensitiveArgumentsAreMasked() {
        Map<String, String> arguments = Map.of(
                "apiKey", "sk-live-123456",
                "userPassword", "hunter2",
                "query", "查一下订单 A-100");

        Map<String, String> redacted = RedactionPolicy.defaults().forArguments(arguments);

        assertThat(redacted.get("apiKey")).isEqualTo(RedactionPolicy.MASK);
        assertThat(redacted.get("userPassword")).isEqualTo(RedactionPolicy.MASK);
        assertThat(redacted.get("query")).contains("A-100");
    }

    @Test
    @DisplayName("手机号与 Bearer 令牌按值遮蔽")
    void sensitiveValuesAreMasked() {
        String text = "调用者手机 13800138000，令牌 Bearer abc.def.ghi";

        String recorded = RedactionPolicy.defaults().forText(text);

        assertThat(recorded).doesNotContain("13800138000");
        assertThat(recorded).doesNotContain("abc.def.ghi");
    }

    @Test
    @DisplayName("长文本保留首尾并附稳定哈希，不可还原")
    void longTextIsCompressedWithStableHash() {
        String text = "A".repeat(40) + "中间机密内容" + "B".repeat(20);

        String first = RedactionPolicy.defaults().forText(text);
        String second = RedactionPolicy.defaults().forText(text);

        assertThat(first).as("同一文本哈希稳定").isEqualTo(second);
        assertThat(first).as("中间内容被丢弃").doesNotContain("中间机密内容");
        assertThat(first).contains("#");

        assertThat(RedactionPolicy.sha256(text))
                .as("不同文本哈希不同")
                .isNotEqualTo(RedactionPolicy.sha256(text + "不同"));
    }

    @Test
    @DisplayName("敏感字段名识别大小写与连字符")
    void sensitiveKeyMatchingIsLenient() {
        assertThat(RedactionPolicy.isSensitiveKey("Authorization")).isTrue();
        assertThat(RedactionPolicy.isSensitiveKey("x-api-key")).isTrue();
        assertThat(RedactionPolicy.isSensitiveKey("client-secret")).isTrue();
        assertThat(RedactionPolicy.isSensitiveKey("orderId")).isFalse();
    }
}
