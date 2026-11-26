package io.github.itaudio.agentplatform.spi.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 消息信封的语义守护。
 *
 * <p><b>本类守护的是「载荷是 {@code byte[]}」这一决定的全部后果</b>：
 * record 的 {@code equals} 对数组走引用比较，
 * 若不显式处理，调用方与测试作者都会踩同一个坑 ——
 * 内容相同但数组实例不同的两个信封被判为不等，
 * 而失败原因与业务无关，纯属噪声。
 */
class MessageEnvelopeTest {

    @Test
    @DisplayName("消息 信封的相等性按载荷内容判定，而非数组引用")
    void equalityComparesPayloadContentRatherThanArrayReference() {
        MessageEnvelope first = envelope("同样的内容");
        MessageEnvelope second = envelope("同样的内容");

        assertThat(first.payload())
                .as("两次构造必须产出不同的数组实例，否则本用例失去意义")
                .isNotSameAs(second.payload());
        assertThat(first)
                .as("载荷内容相同即视为相等 —— 否则调用方无法用信封做等值判断")
                .isEqualTo(second);
        assertThat(first.hashCode())
                .as("哈希码必须与相等性同口径 —— 否则信封放进 Map 后取不出来")
                .isEqualTo(second.hashCode());
    }

    @Test
    @DisplayName("消息 载荷内容不同则信封不相等")
    void differentPayloadsProduceUnequalEnvelopes() {
        MessageEnvelope first = envelope("内容一");
        MessageEnvelope second = envelope("内容二");

        assertThat(first).isNotEqualTo(second);
        assertThat(first.samePayload(second)).isFalse();
    }

    @Test
    @DisplayName("消息 samePayload 按内容比较，且拒绝空信封")
    void samePayloadComparesContentAndRejectsNull() {
        MessageEnvelope envelope = envelope("内容");

        assertThat(envelope.samePayload(envelope("内容"))).isTrue();
        assertThatThrownBy(() -> envelope.samePayload(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("消息 载荷访问器返回副本 —— 已入队消息不得被调用方改写")
    void payloadAccessorReturnsACopy() {
        MessageEnvelope envelope = envelope("原始内容");

        byte[] payload = envelope.payload();
        Arrays.fill(payload, (byte) 0);

        assertThat(new String(envelope.payload(), StandardCharsets.UTF_8))
                .as("调用方改写副本不得影响信封内容 —— 已入队消息必须不可变")
                .isEqualTo("原始内容");
    }

    @Test
    @DisplayName("消息 构造时复制载荷 —— 构造后的改写不得影响信封")
    void constructionCopiesThePayload() {
        byte[] payload = "原始内容".getBytes(StandardCharsets.UTF_8);
        MessageEnvelope envelope = new MessageEnvelope(
                "topic", "tag", "key", payload, "trace", "tenant");

        Arrays.fill(payload, (byte) 0);

        assertThat(new String(envelope.payload(), StandardCharsets.UTF_8))
                .as("构造后改写原数组不得影响信封 —— 否则消息内容会被悄然改写")
                .isEqualTo("原始内容");
    }

    @Test
    @DisplayName("消息 空主题在构造时被拒绝")
    void aBlankTopicIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new MessageEnvelope(
                        "  ", "tag", "key", new byte[0], "trace", "tenant"))
                .as("主题是消息路由的唯一依据 —— 空主题必须在构造时就被拒")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("消息 空载荷在构造时被拒绝")
    void aNullPayloadIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new MessageEnvelope("topic", "tag", "key", null, "trace", "tenant"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("消息 可选字段缺省时补齐为空串与空列表，调用方无需判空")
    void optionalFieldsDefaultToEmptyValues() {
        MessageEnvelope envelope = new MessageEnvelope("topic", null, null, new byte[0], null, null);

        assertThat(envelope.tag()).isEmpty();
        assertThat(envelope.key()).isEmpty();
        assertThat(envelope.traceId()).isEmpty();
        assertThat(envelope.tenantId()).isEmpty();
    }

    @Test
    @DisplayName("消息 主题判定按主题标识匹配")
    void topicMatchingWorks() {
        MessageEnvelope envelope = envelope("内容");

        assertThat(envelope.onTopic("topic")).isTrue();
        assertThat(envelope.onTopic("other-topic")).isFalse();
    }

    /**
     * 构造一条测试用消息信封。
     *
     * @param payload 载荷文本
     * @return 消息信封
     */
    private static MessageEnvelope envelope(String payload) {
        return new MessageEnvelope(
                "topic",
                "tag",
                "key",
                payload.getBytes(StandardCharsets.UTF_8),
                "trace",
                "tenant");
    }
}
