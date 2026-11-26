package io.github.itaudio.agentplatform.spec.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口选择声明的语义守护。
 *
 * <p><b>本类守护的是「定义侧声明端口选择」这一事实</b>：
 * 选择声明必须能被 JSON 往返（它出现在智能体定义里），
 * 且缺省选项映射不得为 {@code null}。
 */
class PortSelectionTest {

    @Test
    @DisplayName("端口标识为空白时被拒")
    void blankPortIdIsRejected() {
        assertThatThrownBy(() -> new PortSelection(" ", "impl-a", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("端口标识");
        assertThatThrownBy(() -> new PortSelection(null, "impl-a", Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("实现标识为空白时被拒")
    void blankImplementationIdIsRejected() {
        assertThatThrownBy(() -> new PortSelection("message.bus", "  ", Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("实现标识");
        assertThatThrownBy(() -> new PortSelection("message.bus", null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("选项缺省为空映射")
    void optionsDefaultToEmptyMap() {
        PortSelection selection = new PortSelection("message.bus", "impl-a", null);

        assertThat(selection.options())
                .as("缺省选项不得为 null —— 解析器要无条件读它")
                .isEmpty();
    }

    @Test
    @DisplayName("可被 Jackson 序列化与反序列化往返")
    void survivesJacksonRoundTrip() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        PortSelection original = new PortSelection(
                "message.bus",
                "impl-a",
                Map.of("queue", "orders", "retries", 3));

        String json = mapper.writeValueAsString(original);
        PortSelection restored = mapper.readValue(json, PortSelection.class);

        assertThat(restored.portId()).isEqualTo("message.bus");
        assertThat(restored.implementationId()).isEqualTo("impl-a");
        assertThat(restored.options()).containsEntry("queue", "orders");
        assertThat(restored)
                .as("往返后必须与原对象等价")
                .isEqualTo(original);
    }

    @Test
    @DisplayName("反序列化缺省选项时补齐为空映射")
    void deserializedSelectionDefaultsOptionsToEmptyMap() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        PortSelection restored = mapper.readValue(
                "{\"portId\":\"message.bus\",\"implementationId\":\"impl-a\"}",
                PortSelection.class);

        assertThat(restored.options()).isEmpty();
    }
}
