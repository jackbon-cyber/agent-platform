package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约测试门禁的契约测试。
 */
class PortContractGateTest {

    /**
     * 构造一个端口实现描述。
     *
     * @param id       实现标识
     * @param portId   端口标识
     * @param priority 优先级
     * @param degraded 是否为降级实现
     * @return 实现描述
     */
    private static PortImplementationDescriptor descriptor(
            String id, String portId, int priority, boolean degraded) {
        return new PortImplementationDescriptor(
                id, portId, new PortCapability(Map.of("degraded", "false")), degraded, priority);
    }

    @Test
    @DisplayName("契约门禁 未验证的实现被拒绝进入装配")
    void unverifiedImplementationIsRejected() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate());
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));

        assertThatThrownBy(() -> registry.verifyContractGate(Set.of("message.bus.rabbit")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("message.bus.rabbit")
                .hasMessageContaining("契约测试");
    }

    @Test
    @DisplayName("契约门禁 已验证的实现允许进入装配")
    void verifiedImplementationIsAccepted() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate());
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));

        PortContractGate gate = registry.contractGate();
        gate.markVerified("message.bus", "message.bus.rabbit");

        assertThatCode(() -> registry.verifyContractGate(Set.of("message.bus.rabbit")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 未启用门禁时放行一切实现")
    void gateIsOptional() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));

        assertThat(registry.contractGate()).isNull();
        assertThatCode(() -> registry.verifyContractGate(Set.of("message.bus.rabbit")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 非强制模式只记录不拒绝")
    void nonEnforcedModeOnlyRecords() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate(false));
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));

        assertThatCode(() -> registry.verifyContractGate(Set.of("message.bus.rabbit")))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 逐端口核对能定位未验证的实现")
    void unverifiedOfLocatesUnverifiedImplementations() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate());
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));
        registry.register(descriptor("message.bus.kafka", "message.bus", 20, false));
        registry.register(descriptor("threat.scanner.local", "threat.scanner", 10, false));

        PortContractGate gate = registry.contractGate();
        gate.markVerified("message.bus", "message.bus.rabbit");

        assertThat(gate.unverifiedOf("message.bus", registry))
                .containsExactly("message.bus.kafka");
        assertThat(gate.unverifiedOf("threat.scanner", registry))
                .containsExactly("threat.scanner.local");
    }

    @Test
    @DisplayName("契约门禁 汇总只列出存在未验证实现的端口")
    void summaryListsOnlyPortsWithUnverifiedImplementations() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate());
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));
        registry.register(descriptor("threat.scanner.local", "threat.scanner", 10, false));

        PortContractGate gate = registry.contractGate();
        gate.markVerified("message.bus", "message.bus.rabbit");

        assertThat(gate.summary(registry))
                .containsOnlyKeys("threat.scanner");
        assertThat(gate.summary(registry).get("threat.scanner"))
                .containsExactly("threat.scanner.local");
    }

    @Test
    @DisplayName("契约门禁 登记参数为空被拒绝")
    void markingRequiresNonBlankIdentifiers() {
        PortContractGate gate = new PortContractGate();

        assertThatThrownBy(() -> gate.markVerified("  ", "impl"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> gate.markVerified("port", "  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("契约门禁 已验证实现清单不可变")
    void verifiedImplementationIdsAreImmutable() {
        PortContractGate gate = new PortContractGate();
        gate.markVerified("message.bus", "message.bus.rabbit");

        Set<String> verified = gate.verifiedImplementationIds();
        assertThat(verified).containsExactly("message.bus.rabbit");
        assertThatThrownBy(() -> verified.add("other"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("契约门禁 空选中集合不触发拒绝")
    void emptySelectionIsAccepted() {
        DefaultPortRegistry registry = new DefaultPortRegistry(new PortContractGate());

        assertThatCode(() -> registry.verifyContractGate(Set.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> registry.verifyContractGate(null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("契约门禁 注册表能列出已登记端口")
    void registryListsRegisteredPorts() {
        DefaultPortRegistry registry = new DefaultPortRegistry();
        registry.register(descriptor("message.bus.rabbit", "message.bus", 10, false));
        registry.register(descriptor("message.bus.kafka", "message.bus", 20, false));
        registry.register(descriptor("threat.scanner.local", "threat.scanner", 10, false));

        assertThat(registry.registeredPortIds())
                .containsExactlyInAnyOrder("message.bus", "threat.scanner");
        assertThat(registry.registeredImplementationIds()).hasSize(3);
        assertThat(registry.implementationsOf("message.bus")).hasSize(2);
        assertThat(List.of(registry.implementationsOf("message.bus").get(0).id()))
                .containsExactly("message.bus.rabbit");
    }
}
