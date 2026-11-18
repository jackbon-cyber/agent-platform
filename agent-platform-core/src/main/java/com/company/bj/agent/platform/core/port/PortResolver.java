package com.company.bj.agent.platform.core.port;

import com.company.bj.agent.platform.spi.port.PortImplementationDescriptor;
import com.company.bj.agent.platform.spi.port.PortRegistry;
import com.company.bj.agent.platform.spi.port.PortResolution;
import com.company.bj.agent.platform.spi.port.PortResolutionException;
import com.company.bj.agent.platform.spec.port.PortSelection;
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

        // ① 显式配置优先 —— 部署侧的指定压过定义里的点名
        Optional<String> explicitlyConfigured = findExplicitlyConfigured(portId, explicitConfig);
        if (explicitlyConfigured.isPresent()) {
            return resolveNamed(portId, candidates, explicitlyConfigured.get(), "显式配置");
        }

        // ② 定义声明次之 —— 定义里点名的实现压过默认值
        Optional<String> declared = findDeclared(portId, selections);
        if (declared.isPresent()) {
            return resolveNamed(portId, candidates, declared.get(), "定义声明");
        }

        // ③ 默认实现 —— 优先级最高的非降级实现
        Optional<PortImplementationDescriptor> defaultImplementation =
                candidates.stream().filter(candidate -> !candidate.degradation()).findFirst();
        if (defaultImplementation.isPresent()) {
            return toResolution(portId, defaultImplementation.get(), "默认实现");
        }

        // ④ 降级实现 —— 只在没有任何非降级实现时才轮到它，且降级显式可见
        Optional<PortImplementationDescriptor> degradation = candidates.stream()
                .filter(PortImplementationDescriptor::degradation)
                .findFirst();
        if (degradation.isPresent()) {
            return toResolution(portId, degradation.get(), "无非降级实现可用，已降级");
        }

        throw new PortResolutionException(
                portId,
                List.of(),
                Map.of("reason", "该端口没有任何候选实现"));
    }

    /**
     * 按名字解析一个被点名的实现 —— 命中即返回，未命中即失败。
     *
     * @param portId          端口标识
     * @param candidates      该端口的候选实现
     * @param implementationId 被点名的实现标识
     * @param source          点名来源（显式配置 / 定义声明），用于失败诊断
     * @return 解析结果
     * @throws PortResolutionException 命名实现未注册时抛出
     */
    private PortResolution resolveNamed(
            String portId,
            List<PortImplementationDescriptor> candidates,
            String implementationId,
            String source) {
        Optional<PortImplementationDescriptor> matched = candidates.stream()
                .filter(candidate -> candidate.id().equals(implementationId))
                .findFirst();
        if (matched.isEmpty()) {
            throw new PortResolutionException(
                    portId,
                    attemptedIds(candidates),
                    diagnosticPayload(candidates, implementationId, source));
        }
        return toResolution(portId, matched.get(), "由" + source + "指定");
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
