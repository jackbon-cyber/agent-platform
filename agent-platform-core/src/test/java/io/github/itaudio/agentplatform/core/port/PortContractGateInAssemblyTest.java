package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约测试门禁接入装配流程的语义守护。
 *
 * <p><b>为什么门禁必须在装配流程内</b>：
 * 契约测试的价值在于「同一端口的多个实现通过同一组断言」。
 * 但这个保证有前提 —— <b>所有实现都真的跑了那组断言</b>。
 * 新增实现时最容易发生的事是：实现写完了、编译过了、单测也过了
 * （因为单测测的是「这个实现的行为」而不是「这个实现与其它实现的一致性」），
 * 但<b>没人把它加进契约测试的参数清单</b>。
 * 后果是：新实现的行为与其它实现不一致，而没有任何测试会失败。
 *
 * <p>本类守护门禁接线的三个要点：
 * <ol>
 *   <li><b>未验证的实现被拒绝</b>：装配期失败，消息含未验证的实现标识；</li>
 *   <li><b>已验证的实现放行</b>：门禁不阻断正常装配；</li>
 *   <li><b>未启用门禁时行为不变</b>：门禁是可选设施，不是装配的前提。</li>
 * </ol>
 */
class PortContractGateInAssemblyTest {

    /** 端口标识 —— 消息总线。 */
    private static final String MESSAGE_BUS = "message.bus";

    /** 未登记进契约测试清单的实现标识。 */
    private static final String UNVERIFIED_IMPL = "message.bus.rocketmq";

    /** 已登记进契约测试清单的实现标识。 */
    private static final String VERIFIED_IMPL = "message.bus.kafka";

    @Test
    @DisplayName("契约门禁 装配期拒绝未通过契约测试的实现")
    void unverifiedImplementationIsRejectedAtAssemblyTime() {
        PortContractGate gate = new PortContractGate();
        DefaultPortRegistry registry = new DefaultPortRegistry(gate);
        registry.register(descriptor(UNVERIFIED_IMPL, 10));
        registry.register(descriptor(VERIFIED_IMPL, 20));

        PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);

        assertThatThrownBy(() -> resolver.resolve(integrationsFor(UNVERIFIED_IMPL)))
                .as("未跑过契约测试的实现不得进入装配")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(UNVERIFIED_IMPL)
                .hasMessageContaining("契约测试");
    }

    @Test
    @DisplayName("契约门禁 已通过契约测试的实现允许装配")
    void verifiedImplementationPassesAssembly() {
        PortContractGate gate = new PortContractGate();
        DefaultPortRegistry registry = new DefaultPortRegistry(gate);
        registry.register(descriptor(UNVERIFIED_IMPL, 10));
        registry.register(descriptor(VERIFIED_IMPL, 20));
        gate.markVerified(MESSAGE_BUS, VERIFIED_IMPL);

        PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);

        assertThatCode(() -> resolver.resolve(integrationsFor(VERIFIED_IMPL)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 未启用门禁时装配行为不变 —— 门禁是可选设施")
    void assemblyWithoutGateIsUnaffected() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(descriptor(UNVERIFIED_IMPL, 10));

        PortAssemblyResolver resolver = new PortAssemblyResolver(registry);

        assertThatCode(() -> resolver.resolve(integrationsFor(UNVERIFIED_IMPL)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 只拦本次选中的实现 —— 备用的未验证实现不阻断当前装配")
    void onlySelectedImplementationsAreChecked() {
        PortContractGate gate = new PortContractGate();
        DefaultPortRegistry registry = new DefaultPortRegistry(gate);
        // 备用适配器优先级更低，本次不会被选中 —— 它没跑过契约测试也不该阻断发布。
        registry.register(descriptor(VERIFIED_IMPL, 10));
        registry.register(descriptor(UNVERIFIED_IMPL, 20));
        gate.markVerified(MESSAGE_BUS, VERIFIED_IMPL);

        PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);

        assertThatCode(() -> resolver.resolve(integrationsFor(VERIFIED_IMPL)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 装配失败时不产出解析结果 —— 门禁在返回之前就拦住")
    void gateFailsBeforeResolutionsAreReturned() {
        PortContractGate gate = new PortContractGate();
        DefaultPortRegistry registry = new DefaultPortRegistry(gate);
        registry.register(descriptor(UNVERIFIED_IMPL, 10));

        PortAssemblyResolver resolver = new PortAssemblyResolver(registry, gate);

        assertThatThrownBy(() -> resolver.resolve(integrationsFor(UNVERIFIED_IMPL)))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 构造一个端口实现描述。
     *
     * @param id       实现标识
     * @param priority 优先级
     * @return 实现描述
     */
    private static PortImplementationDescriptor descriptor(String id, int priority) {
        return new PortImplementationDescriptor(
                id, MESSAGE_BUS, PortCapability.of(), false, priority);
    }

    /**
     * 构造一份声明了指定实现选择的集成声明。
     *
     * @param implementationId 实现标识
     * @return 集成声明列表
     */
    private static List<IntegrationSpec> integrationsFor(String implementationId) {
        return List.of(new IntegrationSpec(
                "mcp-primary",
                "mcp",
                "https://mcp.example.com",
                Boolean.TRUE,
                Map.of(),
                List.of(new PortSelection(MESSAGE_BUS, implementationId, Map.of()))));
    }
}
