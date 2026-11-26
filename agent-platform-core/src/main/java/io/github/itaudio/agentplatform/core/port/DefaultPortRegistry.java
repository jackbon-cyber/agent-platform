package io.github.itaudio.agentplatform.core.port;

import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortImplementationSupplier;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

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

    /** 实现标识 → 实例供给函数；未登记供给的实现无法产出实例。 */
    private final Map<String, Supplier<?>> instanceSuppliers = new LinkedHashMap<>();

    /** 契约测试门禁；为空表示不启用门禁。 */
    private final PortContractGate contractGate;

    /**
     * 构造不带门禁的注册表。
     *
     * <p><b>为什么默认不启用</b>：
     * 注册表是最基础的装配组件，被大量单测直接构造。
     * 让它默认强制门禁，会让每个单测都不得不先登记「已验证」——
     * 那会让门禁变成噪音，久而久之就会被绕过。
     * 门禁由<b>生产装配路径</b>显式启用。
     */
    public DefaultPortRegistry() {
        this(null);
    }

    /**
     * 以契约测试门禁构造。
     *
     * @param contractGate 门禁；传 {@code null} 表示不启用
     */
    public DefaultPortRegistry(PortContractGate contractGate) {
        this.contractGate = contractGate;
    }

    /**
     * 取契约测试门禁。
     *
     * @return 门禁；未启用时返回 {@code null}
     */
    public PortContractGate contractGate() {
        return contractGate;
    }

    /**
     * 核对本次装配选中的实现是否都已通过契约测试。
     *
     * <p><b>为什么放在装配期而不是测试期</b>：
     * 装配期是平台唯一一次能看清全貌的时刻 ——
     * 那时所有选中的实现都还没被使用。
     * 「某个实现从未跑过契约测试」若留到运行期才发现，
     * 意味着它已经在生产上跑过了。
     *
     * @param selectedIds 本次装配选中的实现标识
     * @throws IllegalStateException 存在未通过契约测试的实现时抛出
     */
    public void verifyContractGate(Set<String> selectedIds) {
        if (contractGate == null) {
            return;
        }
        contractGate.verifySelected(this, selectedIds);
    }

    /**
     * 登记一个端口实现<b>及其实例供给</b>。
     *
     * <p><b>为什么描述与供给要一起登记</b>：
     * 描述回答「有哪些候选实现、按什么优先级排」，
     * 供给回答「这个实现的实例怎么造出来」。
     * 分成两次登记会产生一种危险状态 ——
     * 描述已登记（能被解析选中）但供给缺失（实例造不出来），
     * 而那正是「装配期一切正常、首次调用才炸」的状态。
     * 一起登记让这两件事<b>同生共死</b>。
     *
     * <p><b>供给失败时的语义</b>：
     * 供给函数<b>可以抛异常</b> —— 那表示「这个实现在当前环境不可用」
     * （数据库连不上、broker 不可达）。
     * 解析层据此逐级降级到下一个候选实现，并把失败原因记进降级事实。
     *
     * @param supplier 供给描述
     * @throws IllegalArgumentException 供给为 {@code null}、标识重复，
     *         或降级实现的优先级排在同端口非降级实现之前时抛出
     */
    public void registerSupplier(PortImplementationSupplier supplier) {
        if (supplier == null) {
            throw new IllegalArgumentException("端口实现供给不能为空");
        }
        register(supplier.toDescriptor());
        instanceSuppliers.put(supplier.implementationId(), supplier.instanceSupplier());
    }

    /**
     * 供给指定实现的实例。
     *
     * <p><b>为什么缺失供给要报错而不是返回空</b>：
     * 「实现被选中了但造不出实例」是<b>装配期就应当暴露</b>的错误。
     * 返回空会让它漂到首次调用才暴露 —— 那时错误信息已经与病因脱节。
     *
     * @param implementationId 实现标识
     * @return 实现实例
     * @throws IllegalArgumentException 实现标识为空白时抛出
     * @throws IllegalStateException 该实现未登记实例供给时抛出
     */
    public Object supplyInstance(String implementationId) {
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("实现标识不能为空");
        }
        Supplier<?> supplier = instanceSuppliers.get(implementationId.trim());
        if (supplier == null) {
            throw new IllegalStateException(
                    "端口实现未登记实例供给: " + implementationId
                            + "（被选中的实现必须能产出实例 —— 登记描述却不登记供给，"
                            + "会让装配期一切正常、首次调用才失败）");
        }
        return supplier.get();
    }

    /**
     * 判断指定实现是否登记了实例供给。
     *
     * @param implementationId 实现标识
     * @return 已登记时为 {@code true}
     */
    public boolean hasInstanceSupplier(String implementationId) {
        return implementationId != null
                && instanceSuppliers.containsKey(implementationId.trim());
    }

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
     * 返回至少登记了一个实现的全部端口标识。
     *
     * @return 端口标识集合；无注册实现时返回空集合
     */
    @Override
    public Set<String> registeredPortIds() {
        Set<String> portIds = new LinkedHashSet<>();
        for (PortImplementationDescriptor descriptor : implementations.values()) {
            portIds.add(descriptor.portId());
        }
        return Set.copyOf(portIds);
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
