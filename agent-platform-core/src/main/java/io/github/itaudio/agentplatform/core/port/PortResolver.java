package io.github.itaudio.agentplatform.core.port;

import io.github.itaudio.agentplatform.spi.port.CapabilityAware;
import io.github.itaudio.agentplatform.spi.port.PortCapability;
import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import io.github.itaudio.agentplatform.spi.port.PortResolution;
import io.github.itaudio.agentplatform.spi.port.PortResolutionException;
import io.github.itaudio.agentplatform.spec.port.PortSelection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 端口解析器 —— 装配期<b>按配置选定</b>某个端口用哪个实现。
 *
 * <p><b>四级优先级</b>（从高到低）：
 * <ol>
 *   <li><b>显式配置</b> —— 部署侧显式指定「端口 → 实现」；</li>
 *   <li><b>定义声明</b> —— 智能体定义里 {@link PortSelection} 点名；</li>
 *   <li><b>默认实现</b> —— 同端口优先级最高的<b>非降级</b>实现；</li>
 *   <li><b>降级实现</b> —— 同端口优先级最高的降级实现。</li>
 * </ol>
 *
 * <p><b>为什么不把降级混进默认里</b>：降级实现被选中时，
 * 解析结果会标记 {@link PortResolution#degraded()} 为 {@code true} 并带上原因，
 * 使降级<b>显式可见</b> —— 装配快照据此记录「这一层是退而求其次」。
 *
 * <p><b>选不出即失败，不静默回退</b>：显式指定或定义声明的实现不存在时
 * 抛 {@link PortResolutionException}，并在异常里带上端口标识、
 * 已尝试的实现列表与各自的失败原因 ——
 * 装配期的报错必须一次性说清「是哪个端口、试了谁、为什么不行」。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与平台自身的端口契约。
 */
public final class PortResolver {

    /** 端口标识 → 实现标识的显式配置键名后缀。 */
    private static final String IMPLEMENTATION_KEY_SUFFIX = ".implementation";

    /** 端口注册表 —— 候选实现的唯一来源。 */
    private final PortRegistry registry;

    /**
     * 以端口注册表构造解析器。
     *
     * @param registry 端口注册表；不可为 {@code null}
     * @throws IllegalArgumentException 注册表为 {@code null} 时抛出
     */
    public PortResolver(PortRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        this.registry = registry;
    }

    /**
     * 解析指定端口最终选中的实现。
     *
     * <p><b>逐级降级</b>：当首选实现的<b>实例供给失败</b>（数据库连不上、broker 不可达）时，
     * 解析器会依次尝试下一个候选实现，直到某个供给成功。
     * 降级事实与<b>失败原因</b>一并记入解析结果 ——
     * 「换了实现」必须能回答「为什么换」。
     *
     * @param portId        端口标识；不可为空白
     * @param selections    定义侧声明的端口选择；可为 {@code null}（视为无声明）
     * @param explicitConfig 显式配置（键为端口标识，值为实现标识）；可为 {@code null}
     * @return 解析结果
     * @throws IllegalArgumentException 端口标识为空白时抛出
     * @throws PortResolutionException 选不出可用实现时抛出
     */
    public PortResolution resolve(
            String portId,
            List<PortSelection> selections,
            Map<String, String> explicitConfig) {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        List<PortImplementationDescriptor> candidates = registry.implementationsOf(portId);
        assertNamedImplementationIsRegistered(portId, candidates, selections, explicitConfig);
        List<PortImplementationDescriptor> ordered = orderCandidates(portId, candidates, selections, explicitConfig);

        List<String> failures = new ArrayList<>();
        for (PortImplementationDescriptor candidate : ordered) {
            Optional<PortResolution> resolution = tryResolve(portId, candidate, failures);
            if (resolution.isPresent()) {
                return resolution.get();
            }
        }
        throw new PortResolutionException(
                portId,
                attemptedIds(candidates),
                buildFailurePayload(candidates, failures));
    }

    /**
     * 拒绝「点名的实现根本没注册」。
     *
     * <p><b>为什么未注册不能降级</b>：
     * 「显式指定的实现<b>初始化失败</b>」与「显式指定的实现<b>压根不存在</b>」是两件事。
     * 前者是环境问题（数据库连不上）—— 降级到默认实现是合理的，
     * 因为默认实现仍然满足业务需求。
     * 后者是<b>配置错误</b> —— 运维点名了一个不存在的实现，
     * 那几乎总是拼写错误或版本不匹配。
     * 静默降级会让它「看起来能跑」，直到业务方发现行为不对 ——
     * 症状离病因极远。
     * 因此未注册直接失败，并明确说「你要的那个没注册，已注册的候选是这些」。
     *
     * @param portId         端口标识
     * @param candidates     该端口的候选实现
     * @param selections     定义侧声明的端口选择
     * @param explicitConfig 显式配置
     * @throws PortResolutionException 点名的实现未注册时抛出
     */
    private static void assertNamedImplementationIsRegistered(
            String portId,
            List<PortImplementationDescriptor> candidates,
            List<PortSelection> selections,
            Map<String, String> explicitConfig) {
        String explicitlyConfigured = findExplicitlyConfigured(portId, explicitConfig).orElse(null);
        String declared = findDeclared(portId, selections).orElse(null);
        for (NamedImplementation named : new NamedImplementation[] {
                new NamedImplementation(explicitlyConfigured, "显式配置"),
                new NamedImplementation(declared, "定义声明")}) {
            if (named.implementationId() == null) {
                continue;
            }
            boolean registered = candidates.stream()
                    .anyMatch(candidate -> candidate.id().equals(named.implementationId()));
            if (registered) {
                continue;
            }
            throw new PortResolutionException(
                    portId,
                    attemptedIds(candidates),
                    diagnosticPayload(candidates, named.implementationId(), named.source()));
        }
    }

    /**
     * 点名的实现及其来源 —— 只用于「未注册」诊断。
     *
     * @param implementationId 实现标识；可为 {@code null}（表示未点名）
     * @param source           点名来源
     */
    private record NamedImplementation(String implementationId, String source) {
    }

    /**
     * 按「显式配置 &gt; 定义声明 &gt; 默认实现 &gt; 降级实现」排出候选顺序。
     *
     * <p><b>为什么显式/声明指定的排在最前而不是只选它</b>：
     * spec 要求「显式指定的实现初始化失败时降级到默认实现」。
     * 若点名后不再尝试其它候选，那个实现供给一失败就装配失败 ——
     * 降级语义就丢了。
     *
     * @param portId         端口标识
     * @param candidates     该端口的全部候选实现（已按优先级升序）
     * @param selections     定义侧声明的端口选择
     * @param explicitConfig 显式配置
     * @return 候选顺序；显式/声明指定的实现排在最前，其余保持优先级次序
     */
    private static List<PortImplementationDescriptor> orderCandidates(
            String portId,
            List<PortImplementationDescriptor> candidates,
            List<PortSelection> selections,
            Map<String, String> explicitConfig) {
        List<PortImplementationDescriptor> ordered = new ArrayList<>(candidates.size());
        Optional<String> explicitlyConfigured = findExplicitlyConfigured(portId, explicitConfig);
        Optional<String> declared = findDeclared(portId, selections);
        for (String preferred : new String[] {
                explicitlyConfigured.orElse(null), declared.orElse(null)}) {
            if (preferred == null) {
                continue;
            }
            candidates.stream()
                    .filter(candidate -> candidate.id().equals(preferred))
                    .findFirst()
                    .ifPresent(candidate -> {
                        if (!ordered.contains(candidate)) {
                            ordered.add(candidate);
                        }
                    });
        }
        for (PortImplementationDescriptor candidate : candidates) {
            if (!ordered.contains(candidate)) {
                ordered.add(candidate);
            }
        }
        return ordered;
    }

    /**
     * 尝试让一个候选实现真正可用 —— 描述命中且<b>实例供给成功</b>才算可用。
     *
     * <p><b>为什么供给失败也算不可用</b>：
     * 解析结果的价值在于「告诉你这次装配实际用了谁」。
     * 若选中了却造不出实例，那不是「选中了」——
     * 那是一个必须被降级处理的失败。
     *
     * @param portId    端口标识
     * @param candidate 候选实现描述
     * @param failures  失败原因收集器（就地累加）
     * @return 解析结果；该候选不可用时返回空
     */
    private Optional<PortResolution> tryResolve(
            String portId,
            PortImplementationDescriptor candidate,
            List<String> failures) {
        if (!registryHasInstanceSupplier(candidate.id())) {
            // 未登记实例供给的实现只能作为描述参与解析，
            // 不参与「供给失败即降级」的判定 —— 它根本没有供给可言。
            return Optional.of(toResolution(portId, candidate, "候选实现"));
        }
        try {
            Object instance = supplyInstance(candidate.id());
            PortCapability capability = capabilityOf(instance, candidate);
            return Optional.of(new PortResolution(
                    portId,
                    candidate.id(),
                    candidate.degradation(),
                    candidate.degradation() ? "降级实现" : null,
                    capability));
        } catch (RuntimeException exception) {
            failures.add(candidate.id() + ": " + exception.getMessage());
            return Optional.empty();
        }
    }

    /**
     * 判断注册表是否为某实现登记了实例供给。
     *
     * <p><b>为什么做类型探测</b>：
     * {@code PortRegistry} 是 SPI 契约，不该出现「供给」这种装配期设施。
     * 第三方自定义注册表没有供给能力时，探测自然返回 {@code false}。
     *
     * @param implementationId 实现标识
     * @return 已登记时为 {@code true}
     */
    private boolean registryHasInstanceSupplier(String implementationId) {
        return registry instanceof DefaultPortRegistry defaultRegistry
                && defaultRegistry.hasInstanceSupplier(implementationId);
    }

    /**
     * 供给指定实现的实例。
     *
     * @param implementationId 实现标识
     * @return 实例
     */
    private Object supplyInstance(String implementationId) {
        return ((DefaultPortRegistry) registry).supplyInstance(implementationId);
    }

    /**
     * 从实例上读取真实能力维度。
     *
     * <p><b>为什么不用描述里的空能力</b>：
     * 能力维度里有实例派生的值（例如向量维度来自嵌入策略）。
     * 装配期校验「定义要求 vs 实现声明」必须拿真实值比对 ——
     * 用空能力会让校验形同虚设。
     *
     * @param instance   实例
     * @param candidate 候选实现描述（实例不实现能力接口时作为兜底）
     * @return 能力维度
     */
    private static PortCapability capabilityOf(Object instance, PortImplementationDescriptor candidate) {
        if (instance instanceof CapabilityAware capabilityAware) {
            return capabilityAware.capability();
        }
        return candidate.capability();
    }

    /**
     * 汇总各候选的失败原因。
     *
     * @param candidates 候选实现列表
     * @param failures   失败原因列表
     * @return 失败原因映射
     */
    private static Map<String, String> buildFailurePayload(
            List<PortImplementationDescriptor> candidates, List<String> failures) {
        Map<String, String> payload = new LinkedHashMap<>();
        for (PortImplementationDescriptor candidate : candidates) {
            payload.put(candidate.id(), "该实现不可用（实例供给失败或未注册）");
        }
        for (String failure : failures) {
            int separator = failure.indexOf(": ");
            if (separator > 0) {
                payload.put(failure.substring(0, separator), failure.substring(separator + 2));
            }
        }
        if (payload.isEmpty()) {
            payload.put("reason", "该端口没有任何候选实现");
        }
        return payload;
    }

    /**
     * 找出显式配置指定的实现标识。
     *
     * <p><b>配置键的两种形态</b>：既支持「端口标识 → 实现标识」，
     * 也支持「端口标识 + {@code .implementation}」——
     * 后者让同一端口的其余配置项（超时、批量大小等）能与实现选择并列。
     *
     * @param portId        端口标识
     * @param explicitConfig 显式配置；可为 {@code null}
     * @return 被指定的实现标识；未指定时返回空
     */
    private static Optional<String> findExplicitlyConfigured(
            String portId,
            Map<String, String> explicitConfig) {
        if (explicitConfig == null || explicitConfig.isEmpty()) {
            return Optional.empty();
        }
        String implementationId = explicitConfig.get(portId);
        if (implementationId == null || implementationId.isBlank()) {
            implementationId = explicitConfig.get(portId + IMPLEMENTATION_KEY_SUFFIX);
        }
        if (implementationId == null || implementationId.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(implementationId.trim());
    }

    /**
     * 找出定义侧点名的实现标识。
     *
     * @param portId     端口标识
     * @param selections 定义侧声明的端口选择；可为 {@code null}
     * @return 被点名的实现标识；未声明时返回空
     */
    private static Optional<String> findDeclared(String portId, List<PortSelection> selections) {
        if (selections == null || selections.isEmpty()) {
            return Optional.empty();
        }
        for (PortSelection selection : selections) {
            if (selection == null || !portId.equals(selection.portId())) {
                continue;
            }
            return Optional.of(selection.implementationId());
        }
        return Optional.empty();
    }

    /**
     * 把选中的实现描述转成解析结果。
     *
     * @param portId      端口标识
     * @param descriptor  选中的实现描述
     * @param reason      选择原因（降级时即为降级原因）
     * @return 解析结果
     */
    private static PortResolution toResolution(
            String portId,
            PortImplementationDescriptor descriptor,
            String reason) {
        return new PortResolution(
                portId,
                descriptor.id(),
                descriptor.degradation(),
                descriptor.degradation() ? reason : null,
                descriptor.capability());
    }

    /**
     * 取出候选实现的标识清单，按优先级升序。
     *
     * @param candidates 候选实现列表
     * @return 实现标识列表
     */
    private static List<String> attemptedIds(List<PortImplementationDescriptor> candidates) {
        List<String> attempted = new ArrayList<>(candidates.size());
        for (PortImplementationDescriptor candidate : candidates) {
            attempted.add(candidate.id());
        }
        return attempted;
    }

    /**
     * 构造「各实现 → 失败原因」的诊断载荷。
     *
     * <p><b>被点名却未注册的实现也要出现在载荷里</b>：
     * 否则报错只会说「候选里没有它」，而运维真正要确认的是
     * 「我要的那个实现到底有没有被注册」。
     *
     * @param candidates      候选实现列表
     * @param implementationId 被点名但未命中的实现标识
     * @param source          点名来源，用于失败原因描述
     * @return 失败原因映射
     */
    private static Map<String, String> diagnosticPayload(
            List<PortImplementationDescriptor> candidates,
            String implementationId,
            String source) {
        Map<String, String> payload = new LinkedHashMap<>();
        for (PortImplementationDescriptor candidate : candidates) {
            payload.put(candidate.id(), "未命中" + source + "指定的实现 " + implementationId);
        }
        payload.put(implementationId, source + "指定的实现未注册");
        return payload;
    }
}
