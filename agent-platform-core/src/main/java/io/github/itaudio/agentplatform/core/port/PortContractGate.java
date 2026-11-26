package io.github.itaudio.agentplatform.core.port;

import io.github.itaudio.agentplatform.spi.port.PortImplementationDescriptor;
import io.github.itaudio.agentplatform.spi.port.PortRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 契约测试门禁 —— 保证「注册进来的每个实现都已被契约测试验证过」。
 *
 * <p><b>为什么需要这道门禁</b>：
 * 契约测试的价值在于「同一端口的多个实现通过同一组断言」。
 * 但这个保证有一个前提 —— <b>所有实现都真的跑了那组断言</b>。
 * 而新增一个实现时，最容易发生的事是：实现写完了、编译过了、
 * 单测也过了（因为单测测的是「这个实现的行为」而不是「这个实现与其它实现的一致性」），
 * 但<b>没人把它加进契约测试的参数清单</b>。
 * 后果是：新实现的行为与其它实现不一致，而没有任何测试会失败。
 *
 * <p><b>为什么用「标记已验证」而不是自动执行测试</b>：
 * 契约断言在<b>测试作用域</b>里（{@code src/test/java}），
 * 生产代码无法引用它 —— 这正是契约测试的设计意图
 * （断言写在测试侧，实现无法绕过）。
 * 自动执行需要在生产代码里引入测试依赖，会破坏这条边界。
 * 因此门禁的形态是「<b>声明式核对</b>」：
 * 契约测试在跑完后把「我验证了哪些实现」登记进门禁，
 * 装配时门禁核对「注册的实现是否都在已验证集合里」。
 *
 * <p><b>为什么这个门禁放在装配期而不是测试期</b>：
 * 装配期是平台唯一一次能看清全貌的时刻 ——
 * 那时所有选中的实现都还没被使用。
 * 「某个实现从未跑过契约测试」这件事若留到运行期才发现，
 * 意味着它已经在生产上跑过了。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class PortContractGate {

    /** 契约测试验证过的实现标识。 */
    private final Set<String> verifiedImplementationIds = new LinkedHashSet<>();

    /** 契约测试验证过的端口标识。 */
    private final Set<String> verifiedPortIds = new LinkedHashSet<>();

    /** 门禁是否强制执行。 */
    private final boolean enforced;

    /**
     * 构造一个强制执行的门禁。
     */
    public PortContractGate() {
        this(true);
    }

    /**
     * 以是否强制执行构造。
     *
     * @param enforced 是否强制执行；为 {@code false} 时未验证的实现只被记录不被拒绝
     */
    public PortContractGate(boolean enforced) {
        this.enforced = enforced;
    }

    /**
     * 登记「某端口的某实现已通过契约测试」。
     *
     * @param portId          端口标识
     * @param implementationId 实现标识
     * @throws IllegalArgumentException 参数为空白时抛出
     */
    public void markVerified(String portId, String implementationId) {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (implementationId == null || implementationId.isBlank()) {
            throw new IllegalArgumentException("实现标识不能为空");
        }
        verifiedPortIds.add(portId.trim());
        verifiedImplementationIds.add(implementationId.trim());
    }

    /**
     * 判断某实现是否已被契约测试验证过。
     *
     * @param implementationId 实现标识
     * @return 已验证时为 {@code true}
     */
    public boolean isVerified(String implementationId) {
        return implementationId != null
                && verifiedImplementationIds.contains(implementationId.trim());
    }

    /**
     * 取已验证的实现标识清单。
     *
     * @return 实现标识集合
     */
    public Set<String> verifiedImplementationIds() {
        return Set.copyOf(verifiedImplementationIds);
    }

    /**
     * 核对注册表中的实现是否都已通过契约测试。
     *
     * <p><b>为什么只核对「将被装配的实现」而不是全部已注册实现</b>：
     * 注册表里可能登记了本次不使用的实现（例如备用厂商适配器）。
     * 要求它们也都跑过契约测试，会让「为了将来准备」的适配器阻塞当前发布 ——
     * 而那条要求应该由 CI 的契约测试套件承担，而不是由运行期门禁承担。
     * 门禁只管「<b>这次要用的</b>实现是否可信」。
     *
     * @param registry     注册表
     * @param selectedIds  本次装配选中的实现标识
     * @throws IllegalStateException 存在未通过契约测试的实现时抛出
     */
    public void verifySelected(PortRegistry registry, Set<String> selectedIds) {
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        if (selectedIds == null || selectedIds.isEmpty()) {
            return;
        }
        List<String> unverified = new ArrayList<>();
        for (String implementationId : selectedIds) {
            if (!isVerified(implementationId)) {
                unverified.add(implementationId);
            }
        }
        if (unverified.isEmpty()) {
            return;
        }
        String message = "以下实现未通过契约测试，不得进入装配: " + String.join(", ", unverified)
                + "（请把该实现加入对应端口的契约测试参数清单）";
        if (enforced) {
            throw new IllegalStateException(message);
        }
        System.err.println("[port-contract-gate] 非强制模式: " + message);
    }

    /**
     * 核对端口的<b>全部</b>已注册实现是否都已通过契约测试。
     *
     * <p>这是比 {@link #verifySelected} 更严格的一档 ——
     * 它要求某个端口下的每个实现都验证过。
     * 适用于「该端口的实现集合是固定的」的场景；
     * 若平台允许企业自行追加适配器，用 {@link #verifySelected} 更合适。
     *
     * @param portId   端口标识
     * @param registry 注册表
     * @return 未通过契约测试的实现标识清单；全部通过时返回空列表
     */
    public List<String> unverifiedOf(String portId, PortRegistry registry) {
        if (portId == null || portId.isBlank()) {
            throw new IllegalArgumentException("端口标识不能为空");
        }
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        List<String> unverified = new ArrayList<>();
        for (PortImplementationDescriptor descriptor : registry.implementationsOf(portId)) {
            if (!isVerified(descriptor.id())) {
                unverified.add(descriptor.id());
            }
        }
        return List.copyOf(unverified);
    }

    /**
     * 汇总门禁状态，供装配快照与运维查询使用。
     *
     * @param registry 注册表
     * @return 端口标识 → 该端口未验证实现清单的映射
     */
    public Map<String, List<String>> summary(PortRegistry registry) {
        if (registry == null) {
            throw new IllegalArgumentException("端口注册表不能为空");
        }
        Map<String, List<String>> summary = new LinkedHashMap<>();
        for (String portId : registry.registeredPortIds()) {
            List<String> unverified = unverifiedOf(portId, registry);
            if (!unverified.isEmpty()) {
                summary.put(portId, unverified);
            }
        }
        return Map.copyOf(summary);
    }
}
