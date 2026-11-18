package com.company.bj.agent.platform.core.port;

import com.company.bj.agent.platform.spi.port.PortImplementationDescriptor;
import com.company.bj.agent.platform.spi.port.PortRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 默认端口注册表 —— 平台侧登记端口实现的<b>唯一权威表</b>。
 *
 * <p><b>复用既有注册表模式</b>：与 {@code DefaultCapabilityRegistry}
 * 同构 —— {@link LinkedHashMap} 保序注册、注册去重、
 * 非法注册在登记当场就拒。
 *
 * <p><b>重复注册不被静默覆盖（关键约束）</b>：同一实现标识注册两次时
 * 抛 {@link IllegalArgumentException}，后注册者<b>不得</b>覆盖先注册者。
 * 理由是静默覆盖会让装配结果依赖注册顺序，
 * 且被覆盖的实现去向不明 —— 排障时无从知道当时到底装配了哪一个。
 *
 * <p><b>降级实现不得排在非降级实现之前（关键约束）</b>：
 * 降级实现的优先级必须<b>严格大于</b>同端口所有非降级实现，
 * 否则「装配期就退而求其次」会变成默认行为，
 * 降级也就失去了「显式可见」的意义。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型 —— 它只认端口描述契约，
 * 不认任何具体的实现类。
 */
public final class DefaultPortRegistry implements PortRegistry {

    /** 实现标识 → 实现描述，保持注册顺序。 */
    private final Map<String, PortImplementationDescriptor> implementations = new LinkedHashMap<>();

    /** 端口标识 → 该端口的实现标识列表，保持注册顺序。 */
    private final Map<String, List<String>> implementationsByPort = new LinkedHashMap<>();

    @Override
    public void register(PortImplementationDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("端口实现描述不能为空");
        }
        if (implementations.containsKey(descriptor.id())) {
            throw new IllegalArgumentException("端口实现标识重复注册: " + descriptor.id()
                    + "（后注册者不覆盖先注册者）");
        }
        assertDegradationPriorityIsLast(descriptor);

        implementations.put(descriptor.id(), descriptor);
        implementationsByPort
                .computeIfAbsent(descriptor.portId(), portId -> new ArrayList<>())
                .add(descriptor.id());
    }

    @Override
    public List<PortImplementationDescriptor> implementationsOf(String portId) {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        List<String> ids = implementationsByPort.get(portId);
        if (ids == null) {
            return List.of();
        }
        List<PortImplementationDescriptor> ordered = new ArrayList<>(ids.size());
        for (String id : ids) {
            ordered.add(implementations.get(id));
        }
        // 数值小者优先 —— 排序键相同（priority 相同）时按注册顺序保持稳定。
        ordered.sort(Comparator.comparingInt(PortImplementationDescriptor::priority));
        return List.copyOf(ordered);
    }

    @Override
    public Set<String> registeredImplementationIds() {
        return Set.copyOf(implementations.keySet());
    }

    /**
     * 校验「降级实现的优先级严格大于同端口所有非降级实现」这一不变式。
     *
     * <p><b>为什么必须登记当场就拒</b>：等到解析时才发现降级实现排在前面，
     * 那时错误会以「装配结果不符预期」的形式出现 —— 症状离病因很远。
     * 登记期拒掉，错误就发生在它真正发生的地方。
     *
     * <p><b>两个方向都要查</b>：不变式是「同端口内，每个降级实现的优先级
     * 都严格大于每个非降级实现的优先级」。只查「降级实现不得早于非降级实现」
     * 一个方向会漏掉一种情形 ——
     * <b>先注册降级实现、后注册优先级更小的非降级实现</b>，
     * 此时后者会排到降级实现之前，变式同样被破坏。
     * 因此两个方向分别判定：登记降级实现时它必须排在既有非降级实现之后；
     * 登记非降级实现时它必须排在既有降级实现之前。
     *
     * @param descriptor 待注册的实现描述
     * @throws IllegalArgumentException 不变式被破坏时抛出
     */
    private void assertDegradationPriorityIsLast(PortImplementationDescriptor descriptor) {
        for (PortImplementationDescriptor existing : implementationsOf(descriptor.portId())) {
            boolean degradationOutranksNormal =
                    descriptor.degradation() && !existing.degradation()
                            && descriptor.priority() <= existing.priority();
            boolean normalOutranksDegradation =
                    !descriptor.degradation() && existing.degradation()
                            && descriptor.priority() >= existing.priority();
            if (degradationOutranksNormal || normalOutranksDegradation) {
                throw new IllegalArgumentException("降级实现的优先级必须严格大于同端口的非降级实现: "
                        + descriptor.id() + "(" + descriptor.priority() + ") 与 "
                        + existing.id() + "(" + existing.priority() + ") 的先后次序违反该不变式"
                        + "（否则降级会变成默认行为）");
            }
        }
    }
}
