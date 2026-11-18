package com.company.bj.agent.platform.spi.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口契约族的语义守护。
 *
 * <p><b>本类守护的是端口契约层的结构性事实</b>：
 * <ul>
 *   <li>能力维度用键值表达，新增维度不改动契约签名；</li>
 *   <li>实现描述的必填标识与优先级在构造期就被拒；</li>
 *   <li>解析结果不得携带 {@code null} 能力。</li>
 * </ul>
 */
class PortContractTest {

    @Test
    @DisplayName("端口能力缺省构造得到空属性集，而非 null")
    void capabilityDefaultsToEmptyAttributes() {
        PortCapability capability = new PortCapability(null);

        assertThat(capability.attributes())
                .as("缺省构造不得产出 null 属性集 —— 调用方无需判空")
                .isEmpty();
        assertThat(capability.attribute(PortCapability.VECTOR_DIMENSION))
                .as("未声明的维度不得返回 null 之外的语义")
                .isEmpty();
    }

    @Test
    @DisplayName("端口能力可按键取回声明的维度值")
    void capabilityExposesDeclaredDimensions() {
        PortCapability capability = PortCapability.of(PortCapability.VECTOR_DIMENSION, "1024");

        assertThat(capability.attribute(PortCapability.VECTOR_DIMENSION)).contains("1024");
        assertThat(capability.attributes()).containsEntry(PortCapability.VECTOR_DIMENSION, "1024");
    }

    @Test
    @DisplayName("端口能力属性集对外不可变 —— 调用方无法篡改已注册实现的维度")
    void capabilityAttributesAreImmutable() {
        PortCapability capability = PortCapability.of(PortCapability.VECTOR_DIMENSION, "1024");

        assertThatThrownBy(() -> capability.attributes().put("other", "value"))
                .as("属性集必须是不可变的，否则装配期校验的结果可被运行期篡改")
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("实现描述的标识或端口标识为空白时被拒")
    void implementationDescriptorRejectsBlankIdentifiers() {
        assertThatThrownBy(() -> new PortImplementationDescriptor(
                " ", "message.bus", PortCapability.of(), false, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("实现标识");
        assertThatThrownBy(() -> new PortImplementationDescriptor(
                "impl-a", "  ", PortCapability.of(), false, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("端口标识");
        assertThatThrownBy(() -> new PortImplementationDescriptor(
                null, "message.bus", PortCapability.of(), false, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("实现描述的优先级为负时被拒 —— 优先级越小越优先，负值没有意义")
    void implementationDescriptorRejectsNegativePriority() {
        assertThatThrownBy(() -> new PortImplementationDescriptor(
                "impl-a", "message.bus", PortCapability.of(), false, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("优先级");
    }

    @Test
    @DisplayName("实现描述缺省能力集时补齐为空属性集")
    void implementationDescriptorDefaultsCapabilityToEmptyAttributes() {
        PortImplementationDescriptor descriptor = new PortImplementationDescriptor(
                "impl-a", "message.bus", null, false, 10);

        assertThat(descriptor.capability().attributes())
                .as("缺省能力集不得为 null —— 解析结果与装配快照都要读它")
                .isEmpty();
    }

    @Test
    @DisplayName("端口描述的标识为空白时被拒")
    void portDescriptorRejectsBlankIdentifier() {
        assertThatThrownBy(() -> new PortDescriptor(" ", "目的", "边界", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("端口标识");
    }

    @Test
    @DisplayName("解析结果缺省能力集时补齐为空属性集而非 null")
    void resolutionDefaultsCapabilityToEmptyAttributes() {
        PortResolution resolution = new PortResolution(
                "message.bus", "impl-a", false, null, null);

        assertThat(resolution.capability().attributes())
                .as("解析结果会被写进装配快照，null 能力会在落盘时炸掉")
                .isEmpty();
        assertThat(resolution.degradationReason())
                .as("未降级时不得凭空捏造降级原因")
                .isNull();
    }

    @Test
    @DisplayName("解析异常携带端口标识、已尝试的实现列表与各自失败原因")
    void resolutionExceptionCarriesDiagnosticPayload() {
        PortResolutionException exception = new PortResolutionException(
                "message.bus",
                java.util.List.of("impl-a", "impl-b"),
                Map.of("impl-a", "不可用", "impl-b", "维度不匹配"));

        assertThat(exception.portId()).isEqualTo("message.bus");
        assertThat(exception.attemptedImplementationIds()).containsExactly("impl-a", "impl-b");
        assertThat(exception.failureReasons())
                .containsEntry("impl-a", "不可用")
                .containsEntry("impl-b", "维度不匹配");
        assertThat(exception.getMessage())
                .as("异常消息必须能直接定位问题")
                .contains("message.bus")
                .contains("impl-a")
                .contains("impl-b")
                .contains("维度不匹配");
    }

    @Test
    @DisplayName("端口契约族不得引入框架或技术栈类型")
    void portContractsMustNotExposeTechnologyStackTypes() {
        java.util.List<Class<?>> contracts = java.util.List.of(
                PortDescriptor.class,
                PortCapability.class,
                PortImplementationDescriptor.class,
                PortResolution.class,
                PortResolutionException.class,
                PortRegistry.class);

        for (Class<?> contract : contracts) {
            java.lang.reflect.RecordComponent[] components = contract.getRecordComponents();
            if (components != null) {
                for (java.lang.reflect.RecordComponent component : components) {
                    assertThat(component.getGenericType().getTypeName())
                            .as("%s 的字段 %s 不得引用框架或技术栈类型",
                                    contract.getSimpleName(), component.getName())
                            .doesNotStartWith("io.agentscope.")
                            .doesNotStartWith("org.springframework.")
                            .doesNotStartWith("com.fasterxml.jackson.");
                }
            }
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                assertThat(method.getReturnType())
                        .as("%s.%s() 不得返回框架类型", contract.getSimpleName(), method.getName())
                        .isNotEqualTo(Object.class);
            }
        }
    }
}
