package io.github.itaudio.agentplatform.spi.port;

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
    @DisplayName("端口能力的空键、空值或空白键以 IllegalArgumentException 被拒，不得退化成 NPE")
    void capabilityRejectsInvalidDimensionsWithIllegalArgumentException() {
        assertThatThrownBy(() -> PortCapability.of(null, "1024"))
                .as("空键名是配置错误，必须以可定位的参数异常暴露")
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(NullPointerException.class)
                .hasMessageContaining("键名");
        assertThatThrownBy(() -> PortCapability.of(PortCapability.VECTOR_DIMENSION, null))
                .as("空取值是配置错误，必须以可定位的参数异常暴露")
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(NullPointerException.class)
                .hasMessageContaining("取值");
        assertThatThrownBy(() -> PortCapability.of("  ", "1024"))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(NullPointerException.class)
                .hasMessageContaining("键名");
    }

    @Test
    @DisplayName("端口能力构造时含空键或空值的映射以 IllegalArgumentException 被拒")
    void capabilityRejectsInvalidDimensionMaps() {
        java.util.Map<String, String> nullKeyMap = new java.util.HashMap<>();
        nullKeyMap.put(null, "1024");
        java.util.Map<String, String> nullValueMap = new java.util.HashMap<>();
        nullValueMap.put(PortCapability.VECTOR_DIMENSION, null);

        assertThatThrownBy(() -> new PortCapability(nullKeyMap))
                .as("Map.copyOf 遇空键会抛 NPE —— 契约必须先校验再冻结")
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(NullPointerException.class)
                .hasMessageContaining("键名");
        assertThatThrownBy(() -> new PortCapability(nullValueMap))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(NullPointerException.class)
                .hasMessageContaining("取值");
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

        java.util.List<String> violations = new java.util.ArrayList<>();
        for (Class<?> contract : contracts) {
            java.lang.reflect.RecordComponent[] components = contract.getRecordComponents();
            if (components != null) {
                for (java.lang.reflect.RecordComponent component : components) {
                    assertNoTechnologyStackType(component.getGenericType(), contract,
                            "字段 " + component.getName(), violations);
                }
            }
            for (java.lang.reflect.Constructor<?> constructor : contract.getDeclaredConstructors()) {
                java.lang.reflect.Type[] parameterTypes = constructor.getGenericParameterTypes();
                for (int index = 0; index < parameterTypes.length; index++) {
                    assertNoTechnologyStackType(parameterTypes[index], contract,
                            "构造器第 " + (index + 1) + " 个参数", violations);
                }
            }
            for (java.lang.reflect.Method method : contract.getDeclaredMethods()) {
                assertNoTechnologyStackType(method.getGenericReturnType(), contract,
                        "方法 " + method.getName() + " 的返回类型", violations);
                java.lang.reflect.Type[] parameterTypes = method.getGenericParameterTypes();
                for (int index = 0; index < parameterTypes.length; index++) {
                    assertNoTechnologyStackType(parameterTypes[index], contract,
                            "方法 " + method.getName() + " 的第 " + (index + 1) + " 个参数", violations);
                }
            }
        }

        assertThat(violations)
                .as("端口契约族是 SPI 边界 —— 框架类型或厂商 SDK 类型一旦出现在它的公开面上，"
                        + "换实现就得改契约")
                .isEmpty();
    }

    /**
     * 断言给定类型（含泛型实参、数组元素类型）不属于被禁的框架或厂商类型。
     *
     * <p><b>为什么递归查泛型实参</b>：签名里写 {@code List<SomeVendorType>}
     * 同样是把厂商类型带过了边界；只看外层 {@code List} 会漏掉它。
     *
     * @param type       待检查的类型
     * @param owner      拥有该签名的类型
     * @param position   签名位置描述
     * @param violations 违规收集器
     */
    private static void assertNoTechnologyStackType(
            java.lang.reflect.Type type,
            Class<?> owner,
            String position,
            java.util.List<String> violations) {
        if (type instanceof Class<?> raw) {
            String name = raw.getName();
            if (isForbiddenTechnologyStackType(name)) {
                violations.add(owner.getSimpleName() + " 的" + position + " 引用了 " + name);
            }
            if (raw.isArray()) {
                assertNoTechnologyStackType(raw.getComponentType(), owner, position, violations);
            }
            return;
        }
        if (type instanceof java.lang.reflect.ParameterizedType parameterized) {
            assertNoTechnologyStackType(parameterized.getRawType(), owner, position, violations);
            for (java.lang.reflect.Type argument : parameterized.getActualTypeArguments()) {
                assertNoTechnologyStackType(argument, owner, position, violations);
            }
        }
    }

    /**
     * 判断类型名是否属于被禁的框架或厂商类型。
     *
     * <p><b>为什么不只依赖 Enforcer</b>：模块的 {@code bannedDependencies}
     * 只封杀它列举到的构件；本守卫要覆盖更宽的性质 ——
     * Spring 类型、序列化库类型与常见厂商 SDK 类型同样不得进入端口契约。
     *
     * @param typeName 类型全名
     * @return 属于被禁清单返回 {@code true}
     */
    private static boolean isForbiddenTechnologyStackType(String typeName) {
        return typeName.startsWith("io.agentscope.")
                || typeName.startsWith("org.springframework.")
                || typeName.startsWith("com.fasterxml.jackson.")
                || typeName.startsWith("java.sql.")
                || typeName.startsWith("javax.sql.")
                || typeName.startsWith("org.postgresql.")
                || typeName.startsWith("io.kubernetes.")
                || typeName.startsWith("co.elastic.")
                || typeName.startsWith("org.elasticsearch.")
                || typeName.startsWith("software.amazon.awssdk.")
                || typeName.startsWith("dev.langchain4j.")
                || typeName.startsWith("org.springframework.ai.");
    }
}
