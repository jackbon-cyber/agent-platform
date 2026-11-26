package io.github.itaudio.agentplatform.core.capability.port;

import io.github.itaudio.agentplatform.core.capability.skill.SkillCapability;
import io.github.itaudio.agentplatform.core.capability.skill.SkillScannerRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.security.ThreatScannerPort;
import io.github.itaudio.agentplatform.spec.PortImplementationIds;
import java.util.Optional;
import java.util.Set;

/**
 * 威胁扫描端口的绑定器 —— 把 {@code security.threat} 端口接到
 * {@code SkillCapability} 的技能安全扫描器注册表。
 *
 * <p><b>为什么需要契约桥接</b>：
 * 端口侧是 {@link ThreatScannerPort}（通用威胁扫描），
 * 能力侧是 {@code SkillScanner}（技能准入扫描）——
 * 两者契约不同（见 {@link ThreatPortSkillScanner} 的说明），
 * 因此绑定动作包含<b>一次契约转换</b>，而不只是「把实例塞进字段」。
 *
 * <p><b>能力侧标识</b>：使用<b>带前缀</b>的端口实现标识
 * （例如 {@code port:security.threat.http}）——
 * 与「能力侧原生实现」在标识上就能区分，
 * 两者的可用性判定与降级语义不同，不该混为一谈。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的契约。
 */
public final class ThreatScannerPortBinder implements CapabilityPortBinder {

    /** 能力侧落点描述 —— 用于绑定结果记录。 */
    public static final String BINDING_TARGET = "技能安全扫描器注册表";

    @Override
    public String portId() {
        return ThreatScannerPort.PORT_ID;
    }

    @Override
    public Set<String> supportedConfigValues() {
        return PortImplementationIds.ofPort(ThreatScannerPort.PORT_ID);
    }

    @Override
    public Optional<PortBindingResult> bind(
            PortResolution resolution, PortBindingContext context) {
        if (resolution == null) {
            throw new IllegalArgumentException("端口解析结果不能为空");
        }
        if (context == null) {
            throw new IllegalArgumentException("端口绑定上下文不能为空");
        }
        Optional<SkillScannerRegistry> registry = context.registry(SkillScannerRegistry.class);
        if (registry.isEmpty()) {
            // 没有注册表就没有落点 —— 不报错，但也确实没接上。
            return Optional.empty();
        }
        Optional<Object> instance = context.supplyInstance(resolution.implementationId());
        if (instance.isEmpty()) {
            return Optional.empty();
        }
        if (!(instance.get() instanceof ThreatScannerPort scanner)) {
            throw new IllegalStateException(
                    "威胁扫描端口的实现类型不符: " + resolution.implementationId()
                            + "（期望 " + ThreatScannerPort.class.getSimpleName()
                            + "，实际 " + instance.get().getClass().getSimpleName() + "）");
        }
        String scannerId =
                ThreatPortSkillScanner.BRIDGED_SCANNER_ID_PREFIX + resolution.implementationId();
        SkillScannerRegistry target = registry.get();
        ThreatPortSkillScanner bridged = new ThreatPortSkillScanner(scanner);
        target.register(scannerId, bridged);
        // 同时登记为<b>部署级默认扫描器</b> ——
        // 桥接后的扫描器标识带实现标识后缀，每次部署可能不同，
        // 能力装配期需要「取当前部署生效的那个」而非一个写死的标识。
        target.registerDeploymentDefault(bridged);
        return Optional.of(PortBindingResult.of(
                resolution, SkillCapability.CAPABILITY_ID, BINDING_TARGET));
    }
}
