package com.company.bj.agent.platform.core.port;

import com.company.bj.agent.platform.spi.port.PortCapability;
import com.company.bj.agent.platform.spi.port.PortRegistry;
import com.company.bj.agent.platform.spi.port.PortResolution;
import com.company.bj.agent.platform.spi.port.PortResolutionException;
import com.company.bj.agent.platform.spec.IntegrationSpec;
import com.company.bj.agent.platform.spec.port.PortSelection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 装配期端口解析器 —— 把定义里的端口选择变成「本次装配实际用了谁」。
 *
 * <p><b>它把三件事收在一处</b>（拆开会让「装配期失败」的语义散成几条路径）：
 * <ol>
 *   <li><b>收集</b>：从定义的各集成声明里取出端口选择；</li>
 *   <li><b>解析</b>：按「配置指定 &gt; 定义声明 &gt; 默认实现 &gt; 降级实现」
 *       的优先级链为每个端口选出实现；</li>
 *   <li><b>校验</b>：比对定义声明的能力要求与实现声明的能力维度，
 *       不满足则<b>在装配期</b>失败。</li>
 * </ol>
 *
 * <p><b>为什么能力校验必须在装配期</b>：向量维度不匹配若推迟到运行期，
 * 症状会表现为「检索结果莫名其妙为空」—— 离病因极远。
 * 装配期失败能让人在部署那一刻就知道「装的实现和定义要的不是一个东西」。
 *
 * <p><b>重复声明同一端口必须失败</b>：那是定义侧作者的疏漏，
 * 由列表顺序静默裁决会让装配结果依赖于 YAML 里两条声明的先后 ——
 * 换个顺序就换一个实现，却没有任何提示。宁可装配失败也不要这种静默。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的端口契约。
 */
public final class PortAssemblyResolver {

    /** 解析器 —— 四级优先级的实现。 */
    private final PortResolver resolver;

    /**
     * 以端口注册表构造装配期解析器。
     *
     * @param registry 端口注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public PortAssemblyResolver(PortRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        this.resolver = new PortResolver(registry);
    }

    /**
     * 解析定义里的全部端口选择。
     *
     * @param integrations 定义的集成声明列表；可为 {@code null}
     * @return 端口解析结果列表（按端口首次出现的顺序）
     * @throws PortResolutionException 端口选不出可用实现时抛出
     * @throws PortCapabilityMismatchException 能力维度不满足定义要求时抛出
     * @throws IllegalArgumentException 同一端口被重复声明时抛出
     */
    public List<PortResolution> resolve(List<IntegrationSpec> integrations) {
        List<PortSelection> selections = collectSelections(integrations);
        assertNoDuplicatePortSelection(selections);

        List<PortResolution> resolutions = new ArrayList<>(selections.size());
        for (PortSelection selection : selections) {
            PortResolution resolution = resolver.resolve(
                    selection.portId(), selections, Map.of());
            assertCapabilitySatisfied(selection, resolution);
            resolutions.add(resolution);
        }
        return List.copyOf(resolutions);
    }

    /**
     * 收集定义里的全部端口选择，保持首次出现顺序。
     *
     * @param integrations 集成声明列表；可为 {@code null}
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
