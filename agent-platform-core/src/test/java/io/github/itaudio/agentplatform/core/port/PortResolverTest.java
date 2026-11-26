package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.port.PortResolutionException;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 端口注册表与解析器的语义守护。
 *
 * <p><b>本类守护的是「装配期按配置选定实现」的四级优先级</b>：
 * <ol>
 *   <li>显式配置 &gt; 定义声明 &gt; 默认实现 &gt; 降级实现；</li>
 *   <li>重复注册不被静默覆盖；</li>
 *   <li>降级实现不得排在非降级实现之前（否则降级会变成默认行为）。</li>
 * </ol>
 */
class PortResolverTest {

    /** 端口标识 —— 消息总线层。 */
    private static final String MESSAGE_BUS = "message.bus";

    @Test
    @DisplayName("同一实现标识重复注册时被拒，后注册者不得静默覆盖先注册者")
    void duplicateImplementationRegistrationIsRejected() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));

        assertThatThrownBy(() -> registry.register(implementation("impl-a", MESSAGE_BUS, 20)))
                .as("重复注册必须报错 —— 静默覆盖会让装配结果依赖注册顺序")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("impl-a");
        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .as("被拒的注册不得留下残留")
                .hasSize(1);
    }

    @Test
    @DisplayName("同端口的实现按优先级升序返回 —— 数值小者优先")
    void implementationsAreOrderedByAscendingPriority() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-c", MESSAGE_BUS, 30));
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));
        registry.register(implementation("impl-b", MESSAGE_BUS, 20));

        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .extracting(PortImplementationDescriptor::id)
                .containsExactly("impl-a", "impl-b", "impl-c");
    }

    @Test
    @DisplayName("降级实现的优先级必须大于同端口的非降级实现")
    void degradationImplementationMayNotOutrankNonDegradationOne() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-normal", MESSAGE_BUS, 20));

        assertThatThrownBy(() -> registry.register(
                new PortImplementationDescriptor(
                        "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 10)))
                .as("降级实现排在前面会让静默降级变成默认行为")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("impl-degraded");
        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .as("被拒的注册不得留下残留")
                .hasSize(1);
    }

    @Test
    @DisplayName("降级实现的优先级严格大于同端口非降级实现时允许注册")
    void degradationImplementationWithLargerPriorityIsAccepted() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-normal", MESSAGE_BUS, 10));

        registry.register(new PortImplementationDescriptor(
                "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 20));

        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .extracting(PortImplementationDescriptor::id)
                .containsExactly("impl-normal", "impl-degraded");
    }

    @Test
    @DisplayName("先注册降级实现后注册优先级更大的非降级实现同样被拒")
    void nonDegradationImplementationMayNotOutrankRegisteredDegradationOne() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(new PortImplementationDescriptor(
                "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 10));

        assertThatThrownBy(() -> registry.register(implementation("impl-normal", MESSAGE_BUS, 20)))
                .as("不变式是双向的 —— 后注册者同样不得破坏它")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("impl-normal");
        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .as("被拒的注册不得留下残留")
                .hasSize(1);
    }

    @Test
    @DisplayName("先注册降级实现后注册优先级更小的非降级实现被接受 —— 排序次序仍然成立")
    void nonDegradationImplementationWithSmallerPriorityIsAccepted() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(new PortImplementationDescriptor(
                "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 20));

        registry.register(implementation("impl-normal", MESSAGE_BUS, 10));

        assertThat(registry.implementationsOf(MESSAGE_BUS))
                .as("非降级实现排在降级实现之前，不变式成立")
                .extracting(PortImplementationDescriptor::id)
                .containsExactly("impl-normal", "impl-degraded");
    }

    @Test
    @DisplayName("已注册实现标识集合反映全部注册")
    void registeredImplementationIdsReflectRegistrations() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));

        assertThat(registry.registeredImplementationIds()).containsExactly("impl-a");
    }

    @Test
    @DisplayName("显式配置指定的实现优先于定义声明的实现")
    void explicitConfigurationBeatsDefinitionSelection() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-explicit", MESSAGE_BUS, 20));
        registry.register(implementation("impl-declared", MESSAGE_BUS, 10));
        PortResolver resolver = new PortResolver(registry);

        PortResolution resolution = resolver.resolve(
                MESSAGE_BUS,
                List.of(new PortSelection(MESSAGE_BUS, "impl-declared", Map.of())),
                Map.of(MESSAGE_BUS, "impl-explicit"));

        assertThat(resolution.implementationId()).isEqualTo("impl-explicit");
        assertThat(resolution.degraded()).isFalse();
    }

    @Test
    @DisplayName("无显式配置时采用定义声明的实现")
    void definitionSelectionBeatsDefaultImplementation() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-declared", MESSAGE_BUS, 20));
        registry.register(implementation("impl-default", MESSAGE_BUS, 10));
        PortResolver resolver = new PortResolver(registry);

        PortResolution resolution = resolver.resolve(
                MESSAGE_BUS,
                List.of(new PortSelection(MESSAGE_BUS, "impl-declared", Map.of())),
                Map.of());

        assertThat(resolution.implementationId()).isEqualTo("impl-declared");
    }

    @Test
    @DisplayName("既无显式配置也无定义声明时采用优先级最高的非降级实现")
    void defaultImplementationIsTheBestNonDegradationCandidate() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-default", MESSAGE_BUS, 10));
        registry.register(implementation("impl-other", MESSAGE_BUS, 20));
        registry.register(new PortImplementationDescriptor(
                "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 30));
        PortResolver resolver = new PortResolver(registry);

        PortResolution resolution = resolver.resolve(MESSAGE_BUS, List.of(), Map.of());

        assertThat(resolution.implementationId()).isEqualTo("impl-default");
        assertThat(resolution.degraded()).isFalse();
    }

    @Test
    @DisplayName("只有降级实现可选时采用降级实现，并在结果中显式标记降级")
    void degradationImplementationIsUsedAndMarkedWhenOnlyOption() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(new PortImplementationDescriptor(
                "impl-degraded", MESSAGE_BUS, PortCapability.of(), true, 10));
        PortResolver resolver = new PortResolver(registry);

        PortResolution resolution = resolver.resolve(MESSAGE_BUS, List.of(), Map.of());

        assertThat(resolution.implementationId()).isEqualTo("impl-degraded");
        assertThat(resolution.degraded())
                .as("降级必须显式可见，不得静默")
                .isTrue();
        assertThat(resolution.degradationReason())
                .as("降级必须带原因，否则快照里只看到降级标记却不知为何")
                .isNotBlank();
    }

    @Test
    @DisplayName("显式指定的实现未注册时抛出解析异常，消息含端口标识与已尝试的实现列表")
    void unknownExplicitImplementationFailsWithDiagnosticMessage() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));
        PortResolver resolver = new PortResolver(registry);

        assertThatThrownBy(() -> resolver.resolve(
                MESSAGE_BUS,
                List.of(),
                Map.of(MESSAGE_BUS, "impl-missing")))
                .isInstanceOf(PortResolutionException.class)
                .hasMessageContaining(MESSAGE_BUS)
                .hasMessageContaining("impl-missing")
                .hasMessageContaining("impl-a");
    }

    @Test
    @DisplayName("全部候选不可用时抛出解析异常，消息含每个候选的失败原因")
    void allCandidatesUnavailableFailsWithPerCandidateReasons() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));
        registry.register(implementation("impl-b", MESSAGE_BUS, 20));
        PortResolver resolver = new PortResolver(registry);

        assertThatThrownBy(() -> resolver.resolve(
                MESSAGE_BUS,
                List.of(new PortSelection(MESSAGE_BUS, "impl-missing", Map.of())),
                Map.of()))
                .isInstanceOf(PortResolutionException.class)
                .satisfies(thrown -> {
                    PortResolutionException failure = (PortResolutionException) thrown;
                    assertThat(failure.attemptedImplementationIds())
                            .as("已尝试的实现清单必须完整")
                            .containsExactly("impl-a", "impl-b");
                    assertThat(failure.failureReasons())
                            .as("每个候选的失败原因都要留痕")
                            .containsKeys("impl-a", "impl-b", "impl-missing");
                })
                .hasMessageContaining("impl-a")
                .hasMessageContaining("impl-b")
                .hasMessageContaining("impl-missing");
    }

    @Test
    @DisplayName("端口无任何候选实现时抛出解析异常")
    void portWithoutCandidatesFailsWithDiagnosticMessage() {
        PortResolver resolver = new PortResolver(new DefaultPortRegistry());

        assertThatThrownBy(() -> resolver.resolve(MESSAGE_BUS, List.of(), Map.of()))
                .isInstanceOf(PortResolutionException.class)
                .hasMessageContaining(MESSAGE_BUS);
    }

    @Test
    @DisplayName("定义声明的实现未注册时抛出解析异常并指明缺失的实现")
    void unknownDeclaredImplementationFailsWithDiagnosticMessage() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(implementation("impl-a", MESSAGE_BUS, 10));
        PortResolver resolver = new PortResolver(registry);

        assertThatThrownBy(() -> resolver.resolve(
                MESSAGE_BUS,
                List.of(new PortSelection(MESSAGE_BUS, "impl-missing", Map.of())),
                Map.of()))
                .isInstanceOf(PortResolutionException.class)
                .hasMessageContaining(MESSAGE_BUS)
                .hasMessageContaining("impl-missing");
    }

    @Test
    @DisplayName("解析结果携带所选实现声明的能力维度")
    void resolutionCarriesSelectedImplementationCapability() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(new PortImplementationDescriptor(
                "impl-a",
                MESSAGE_BUS,
                PortCapability.of(PortCapability.VECTOR_DIMENSION, "1024"),
                false,
                10));
        PortResolver resolver = new PortResolver(registry);

        PortResolution resolution = resolver.resolve(MESSAGE_BUS, List.of(), Map.of());

        assertThat(resolution.capability().attribute(PortCapability.VECTOR_DIMENSION))
                .contains("1024");
    }

    @Test
    @DisplayName("端口标识为空白时被拒")
    void blankPortIdIsRejected() {
        PortResolver resolver = new PortResolver(new DefaultPortRegistry());

        assertThatThrownBy(() -> resolver.resolve("  ", List.of(), Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("端口标识");
    }

    /**
     * 构造一份非降级实现描述。
     *
     * @param id       实现标识
     * @param portId   端口标识
     * @param priority 优先级（数值小者优先）
     * @return 实现描述
     */
    private static PortImplementationDescriptor implementation(String id, String portId, int priority) {
        return new PortImplementationDescriptor(id, portId, PortCapability.of(), false, priority);
    }
}
