package io.github.itaudio.agentplatform.core.port;

import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.port.PortResolutionException;
import io.github.itaudio.agentplatform.spec.IntegrationSpec;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 装配期端口解析器 —— 把定义里的端口选择变成「本次装配实际用了谁」。
 *
 * <p><b>它把四件事收在一处</b>（拆开会让「装配期失败」的语义散成几条路径）：
    20| * <ol>
 *   <li><b>收集</b>：从定义的各集成声明里取出端口选择；</li>
 *   <li><b>解析</b>：按「配置指定 &gt; 定义声明 &gt; 默认实现 &gt; 降级实现」
 *       的优先级链为每个端口选出实现；</li>
 *   <li><b>校验</b>：比对定义声明的能力要求与实现声明的能力维度，
 *       不满足则<b>在装配期</b>失败；</li>
 *   <li><b>门禁</b>：核对选中的实现是否都跑过契约测试 ——
 *       未跑过的实现不得进入装配。</li>
 * </ol>
 *
 * <p><b>为什么能力校验必须在装配期</b>：向量维度不匹配若推迟到运行期，
 * 症状会表现为「检索结果莫名其妙为空」—— 离病因极远。
    30| * 装配期失败能让人在部署那一刻就知道「装的实现和定义要的不是一个东西」。
 *
 * <p><b>为什么契约门禁也必须在装配期</b>：
 * 契约测试的价值在于「同一端口的多个实现通过同一组断言」。
 * 但这个保证有前提 —— <b>所有实现都真的跑了那组断言</b>。
 * 新增实现时最容易发生的事是：实现写完了、编译过了、单测也过了，
 * 但<b>没人把它加进契约测试的参数清单</b>。
 * 后果是新实现与其它实现行为不一致，而没有任何测试会失败。
 * 装配期是平台唯一一次能看清全貌的时刻 ——
 * 那时所有选中的实现都还没被使用；
 * 「某个实现从未跑过契约测试」若留到运行期才发现，意味着它已经在生产上跑过了。
 *
 * <p><b>重复声明同一端口必须失败</b>：那是定义侧作者的疏漏，
 * 由列表顺序静默裁决会让装配结果依赖于 YAML 里两条声明的先后 ——
    40| * 换个顺序就换一个实现，却没有任何提示。宁可装配失败也不要这种静默。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的端口契约。
 */
public final class PortAssemblyResolver {

    /** 解析器 —— 四级优先级的实现。 */
    private final PortResolver resolver;

    /** 端口注册表 —— 门禁核对「已注册实现」时需要。 */
    private final PortRegistry registry;

    /** 契约测试门禁；为空表示不启用门禁。 */
    private final PortContractGate contractGate;

    /** 部署侧的显式配置 —— 端口标识 → 实现标识；为空表示无显式配置。 */
    private final Map<String, String> explicitConfig;

    /**
     * 以端口注册表构造装配期解析器（不启用契约门禁）。
     *
     * @param registry 端口注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public PortAssemblyResolver(PortRegistry registry) {
        this(registry, null);
    }

    /**
     * 以端口注册表与契约门禁构造装配期解析器。
     *
     * @param registry     端口注册表；不可为 {@code null}
     * @param contractGate 契约测试门禁；传 {@code null} 表示不启用
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public PortAssemblyResolver(PortRegistry registry, PortContractGate contractGate) {
        this(registry, contractGate, Map.of());
    }

    /**
     * 以端口注册表、契约门禁与部署侧显式配置构造装配期解析器。
     *
     * <p><b>为什么显式配置是构造期参数而不是方法参数</b>：
     * 显式配置描述的是「<b>这次部署</b>选哪些实现」，
     * 它与注册表、门禁一样是装配期的环境事实。
     * 把它放进构造期，解析结果的口径就是固定的 ——
     * 而不是一个可以在中途被换掉的入参。
     *
     * @param registry      端口注册表；不可为 {@code null}
     * @param contractGate  契约测试门禁；传 {@code null} 表示不启用
     * @param explicitConfig 部署侧显式配置（端口标识 → 实现标识）；传 {@code null} 表示无
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public PortAssemblyResolver(
            PortRegistry registry,
            PortContractGate contractGate,
            Map<String, String> explicitConfig) {
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        this.registry = registry;
        this.resolver = new PortResolver(registry);
        this.contractGate = contractGate;
        this.explicitConfig = explicitConfig == null ? Map.of() : Map.copyOf(explicitConfig);
    }

    /**
     * 解析定义里的全部端口选择。
     *
     * @param integrations 定义的集成声明列表；可为 {@code null}
     * @return 端口解析结果列表（按端口首次出现的顺序）
     * @throws PortResolutionException 端口选不出可用实现时抛出
     * @throws PortCapabilityMismatchException 能力维度不满足定义要求时抛出
     * @throws IllegalStateException 选中的实现未通过契约测试时抛出
     * @throws IllegalArgumentException 同一端口被重复声明时抛出
     */
    public List<PortResolution> resolve(List<IntegrationSpec> integrations) {
        List<PortSelection> selections = collectSelections(integrations);
        assertNoDuplicatePortSelection(selections);

        // 端口来源有两处：定义里声明的，与部署配置指定的 ——
        // 后者即便定义没提也要解析，否则「部署配置选实现」就是一句空话。
        List<String> portIds = resolvePortIds(selections);
        if (portIds.isEmpty()) {
            return List.of();
        }

        List<PortResolution> resolutions = new ArrayList<>(portIds.size());
        for (String portId : portIds) {
            PortResolution resolution = resolver.resolve(portId, selections, explicitConfig);
            assertCapabilitySatisfied(selectionOf(selections, portId), resolution);
            resolutions.add(resolution);
        }
        verifyContractGate(resolutions);
        return List.copyOf(resolutions);
    }

    /**
     * 列出本次要解析的端口标识 —— 定义声明的与部署配置指定的，合并去重。
     *
     * <p><b>为什么部署配置指定的端口也要解析</b>：
     * 「部署配置说这个端口用哪个实现」若只在定义也声明了该端口时才生效，
     * 那部署配置就<b>不能独立于定义起作用</b> ——
     * 而「后端选择来自部署配置」正是这条能力存在的理由。
     * 定义不声明端口是常见情形（定义只关心业务能力，不关心底层连哪个库），
     * 此时部署配置必须能独立决定落点。
     *
     * <p><b>顺序：先定义后配置</b>：
     * 顺序决定快照里端口的出现次序，
     * 而快照是要被人读的 —— 先出现定义声明的端口更符合阅读直觉。
     *
     * @param selections 定义侧声明的端口选择
     * @return 端口标识清单（保持首次出现顺序）
     */
    private List<String> resolvePortIds(List<PortSelection> selections) {
        Set<String> portIds = new LinkedHashSet<>();
        for (PortSelection selection : selections) {
            portIds.add(selection.portId());
        }
        portIds.addAll(explicitConfig.keySet());
        return List.copyOf(portIds);
    }

    /**
     * 找出某端口的定义侧声明。
     *
     * @param selections 定义侧声明的端口选择
     * @param portId     端口标识
     * @return 声明；未声明时返回 {@code null}
     */
    private static PortSelection selectionOf(List<PortSelection> selections, String portId) {
        for (PortSelection selection : selections) {
            if (selection != null && portId.equals(selection.portId())) {
                return selection;
            }
        }
        return null;
    }

    /**
     * 核对本次解析选中的实现是否都跑过契约测试。
     *
     * <p><b>为什么只核对「本次选中的」而不是「全部已注册的」</b>：
     * 注册表里可能登记了本次不使用的实现（例如备用厂商适配器）。
     * 要求它们也都跑过契约测试，会让「为了将来准备」的适配器阻塞当前发布 ——
     * 而那条要求应该由 CI 的契约测试套件承担，而不是由运行期门禁承担。
     * 门禁只管「<b>这次要用的</b>实现是否可信」。
     *
     * @param resolutions 本次解析结果
     * @throws IllegalStateException 存在未通过契约测试的实现时抛出
     */
    private void verifyContractGate(List<PortResolution> resolutions) {
        if (contractGate == null || resolutions.isEmpty()) {
            return;
        }
        Set<String> selectedIds = new LinkedHashSet<>(resolutions.size());
        for (PortResolution resolution : resolutions) {
            selectedIds.add(resolution.implementationId());
        }
        contractGate.verifySelected(registry, selectedIds);
    }

    /**
     * 收集定义里的全部端口选择，保持首次出现顺序。
     *
     * @param integrations 定义的集成声明列表；可为 {@code null}
     * @return 端口选择列表
     */
    private static List<PortSelection> collectSelections(List<IntegrationSpec> integrations) {
        List<PortSelection> selections = new ArrayList<>();
        if (integrations == null) {
            return selections;
        }
        for (IntegrationSpec integration : integrations) {
            if (integration == null || integration.ports() == null) {
                continue;
            }
            for (PortSelection selection : integration.ports()) {
                if (selection != null) {
                    selections.add(selection);
                }
            }
        }
        return selections;
    }

    /**
     * 拒绝「同一端口被声明多次」。
     *
     * <p><b>为什么不在解析器里处理</b>：解析器面对的是「按端口查一条声明」，
     * 它天然只能拿到第一条；重复检测是<b>定义整体</b>的性质，
     * 放在装配期这一层才看得全。
     *
     * @param selections 端口选择列表
     * @throws IllegalArgumentException 同一端口被重复声明时抛出
     */
    private static void assertNoDuplicatePortSelection(List<PortSelection> selections) {
        Map<String, String> declaredImplementations = new LinkedHashMap<>();
        Set<String> duplicated = new LinkedHashSet<>();
        for (PortSelection selection : selections) {
            String portId = selection.portId();
            String previous = declaredImplementations.putIfAbsent(portId, selection.implementationId());
            if (previous != null) {
                duplicated.add(portId);
            }
        }
        if (duplicated.isEmpty()) {
            return;
        }
        throw new IllegalArgumentException(
                "同一端口被重复声明: " + duplicated
                        + "（每个端口只能声明一次 —— 由列表顺序静默裁决会让装配结果依赖于声明先后）");
    }

    /**
     * 校验所选实现是否满足定义声明的能力要求。
     *
     * <p><b>为什么要求是「等于」而不是「大于等于」</b>：向量维度这类能力
     * 是<b>精确匹配</b>的语义 —— 1024 维的向量库接不了 768 维的查询，
     * 反之亦然。若某个维度是「至少」语义，实现方应当用别的键名表达，
     * 否则同一个键在不同实现上语义会漂移。
     *
     * @param selection 定义侧的选择声明（携带能力要求）
     * @param resolution 解析结果（携带实现声明的能力维度）
     * @throws PortCapabilityMismatchException 能力维度不满足时抛出
     */
    private static void assertCapabilitySatisfied(PortSelection selection, PortResolution resolution) {
        if (selection == null) {
            // 该端口来自部署配置而非定义声明 ——
            // 定义没写能力要求，平台不替它猜一个。
            return;
        }
        Map<String, String> required = selection.requiredCapability();
        if (required.isEmpty()) {
            return;
        }
        PortCapability capability = resolution.capability();
        for (Map.Entry<String, String> requirement : required.entrySet()) {
            String dimension = requirement.getKey();
            String expected = requirement.getValue();
            String actual = capability.attribute(dimension).orElse(null);
            if (!expected.equals(actual)) {
                throw new PortCapabilityMismatchException(
                        resolution.portId(), dimension, expected, actual);
            }
        }
    }
}
