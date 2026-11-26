package io.github.itaudio.agentplatform.runtime;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.spi.governance.AgentHandleCache;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.AuditAction;
import io.github.itaudio.agentplatform.spi.governance.AuditResult;
import io.github.itaudio.agentplatform.spi.governance.CurrentVersionPointer;
import io.github.itaudio.agentplatform.spi.governance.GovernanceAuditRecorder;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能体运行时装配入口 —— 业务工程通过 Starter 获得的核心入口。
 *
 * <p><b>它做什么</b>：按智能体名称与版本找到已发布的定义，
 * 装配成可运行的智能体句柄，并把一次输入交给 {@link AgentInvoker} 执行。
 *
 * <p><b>装配结果被缓存</b>：同一名称+版本的定义装配一次即可复用 ——
 * 装配要跑完整的能力校验与拓扑排序，每次交互都重装配既慢又没意义。
 * 缓存键含版本号，因此发布新版本不会命中旧缓存。
 *
 * <p><b>框架类型不出现在本类</b>：句柄是平台侧的
 * {@link AgentHandle}，调用走 {@link AgentInvoker} 端口。
 *
 * <p><b>「当前生效版本」读的是注册中心的指针</b>：不按版本登记顺序猜 ——
 * 回滚到 1.0.0 之后，注册中心说生效的是 1.0.0，
 * 运行时装配入口就<b>也</b>用 1.0.0。两边对「当前生效版本」给出一致的答案。
 */
public final class AgentRuntime implements AgentHandleCache {

    /** 装配门面。 */
    private final AgentAssembler assembler;

    /** 版本存储 —— 按名称与版本找到已发布的定义。 */
    private final AgentVersionStore versionStore;

    /** 调用端口。 */
    private final AgentInvoker invoker;

    /** 租户解析器 —— 装配上下文的租户来源。 */
    private final TenantResolver tenantResolver;

    /** 「当前生效版本」指针 —— 与注册中心共享同一份事实。 */
    private final CurrentVersionPointer currentVersions;

    /** 治理面审计出口 —— 运行成败经此进入审计中心。 */
    private final GovernanceAuditRecorder auditRecorder;

    /** 已装配的智能体缓存，键为「名称 + 版本」的结构化键。 */
    private final Map<AssemblyKey, AgentHandle> assembled = new ConcurrentHashMap<>();

    /**
     * 构造运行时装配入口 —— 不带指针与审计出口。
     *
     * <p>本重载为<b>便捷入口</b>：无指针时「当前生效版本」退化为
     * 「第一个未归档版本」（历史行为），且不记运行审计。
     * 需要与注册中心共享指针、或需要运行审计时，
     * 请用接收 {@link CurrentVersionPointer} 与 {@link GovernanceAuditRecorder} 的重载。
     *
     * @param assembler      装配门面
     * @param versionStore   版本存储
     * @param invoker        调用端口
     * @param tenantResolver 租户解析器
     */
    public AgentRuntime(
            AgentAssembler assembler,
            AgentVersionStore versionStore,
            AgentInvoker invoker,
            TenantResolver tenantResolver) {
        this(assembler, versionStore, invoker, tenantResolver, null, null);
    }

    /**
     * 构造运行时装配入口。
     *
     * @param assembler       装配门面
     * @param versionStore    版本存储
     * @param invoker         调用端口
     * @param tenantResolver  租户解析器
     * @param currentVersions 「当前生效版本」指针；可为 {@code null}
     * @param auditRecorder   治理面审计出口；可为 {@code null}（不记审计）
     */
    public AgentRuntime(
            AgentAssembler assembler,
            AgentVersionStore versionStore,
            AgentInvoker invoker,
            TenantResolver tenantResolver,
            CurrentVersionPointer currentVersions,
            GovernanceAuditRecorder auditRecorder) {
        this.assembler = assembler;
        this.versionStore = versionStore;
        this.invoker = invoker;
        this.tenantResolver = tenantResolver;
        this.currentVersions = currentVersions;
        this.auditRecorder = auditRecorder;
    }

    /**
     * 按名称与版本装配出可运行的智能体。
     *
     * <p><b>装配是幂等的</b>：同一名称+版本重复调用得到等价结果，
     * 且第二次直接命中缓存。
     *
     * @param agentName 智能体名称
     * @param version   版本号；为空时取当前生效版本
     * @return 智能体句柄
     * @throws IllegalStateException 版本不存在或定义非法时抛出
     */
    public AgentHandle assemble(String agentName, String version) {
        AssemblyKey key = new AssemblyKey(agentName, version);
        AgentHandle cached = assembled.get(key);
        if (cached != null) {
            return cached;
        }
        String requestedVersion = version;
        String resolvedVersion = requestedVersion;
        if (resolvedVersion == null || resolvedVersion.isBlank()) {
            resolvedVersion = currentVersionOf(agentName)
                    .orElseThrow(() -> new IllegalStateException(
                            "智能体没有生效版本: " + agentName));
        }
        final String effectiveVersion = resolvedVersion;
        AgentVersion published = versionStore.find(agentName, effectiveVersion)
                .orElseThrow(() -> new IllegalStateException(
                        "智能体版本不存在: " + agentName + "@" + effectiveVersion));
        AgentSpec spec = parse(published);
        AgentHandle handle = assembler.assemble(
                spec, RuntimeCapabilityContext.create(spec, tenantResolver));
        // 用<b>解析后的实际版本</b>作为键 ——
        // 否则以「当前生效版本」装配的句柄会存在 {@code name@null} 这个键下，
        // 与按显式版本装配的句柄各占一份，缓存失去意义。
        assembled.put(new AssemblyKey(agentName, effectiveVersion), handle);
        return handle;
    }

    /**
     * 执行一次交互。
     *
     * <p><b>运行成败进审计</b>：9.9 要求审计覆盖「运行成败」。
     * 成功记 {@link AuditAction#RUN_SUCCEEDED}，失败记
     * {@link AuditAction#RUN_FAILED} ——
     * 由平台行为本身产生审计，而不是靠调用方手工注入。
     *
     * @param agentName 智能体名称
     * @param version   版本号；为空时取当前生效版本
     * @param sessionId 会话标识
     * @param input     用户输入
     * @return 调用结果
     * @throws IllegalStateException 版本不存在或装配失败时抛出
     */
    public AgentInvoker.InvocationResult invoke(
            String agentName, String version, String sessionId, String input) {
        String effectiveVersion = resolveEffectiveVersion(agentName, version);
        try {
            // 装配产出的句柄必须传给调用端口 ——
            // 端口需要据此定位「要调用的那个智能体」，句柄被丢弃则实现无从下手。
            AgentHandle handle = assemble(agentName, effectiveVersion);
            AgentInvoker.InvocationResult result = invoker.invoke(handle, sessionId, input);
            auditRun(agentName, effectiveVersion, sessionId, result);
            return result;
        } catch (RuntimeException failure) {
            auditRunFailure(agentName, effectiveVersion, sessionId, failure);
            throw failure;
        }
    }

    /**
     * 解析本次运行实际使用的版本号。
     *
     * @param agentName 智能体名称
     * @param version   显式指定的版本号；为空时取当前生效版本
     * @return 实际使用的版本号
     * @throws IllegalStateException 无生效版本时抛出
     */
    private String resolveEffectiveVersion(String agentName, String version) {
        if (version != null && !version.isBlank()) {
            return version;
        }
        return currentVersionOf(agentName)
                .orElseThrow(() -> new IllegalStateException(
                        "智能体没有生效版本: " + agentName));
    }

    /**
     * 记录一次成功或失败的运行。
     *
     * @param agentName    智能体名称
     * @param version      实际使用的版本号
     * @param sessionId    会话标识
     * @param result       调用结果
     */
    private void auditRun(
            String agentName,
            String version,
            String sessionId,
            AgentInvoker.InvocationResult result) {
        if (auditRecorder == null) {
            return;
        }
        boolean success = result != null && result.success();
        auditRecorder.record(
                sessionId == null || sessionId.isBlank() ? agentName : sessionId,
                success ? AuditAction.RUN_SUCCEEDED : AuditAction.RUN_FAILED,
                agentName + "@" + version,
                success ? AuditResult.SUCCESS : AuditResult.FAILURE,
                success
                        ? "智能体 " + agentName + " 运行成功"
                        : "智能体 " + agentName + " 运行失败: "
                                + (result == null ? "未知错误" : result.error()));
    }

    /**
     * 记录一次抛异常的运行失败。
     *
     * @param agentName 智能体名称
     * @param version   实际使用的版本号
     * @param sessionId 会话标识
     * @param failure   失败原因
     */
    private void auditRunFailure(
            String agentName, String version, String sessionId, RuntimeException failure) {
        if (auditRecorder == null) {
            return;
        }
        auditRecorder.record(
                sessionId == null || sessionId.isBlank() ? agentName : sessionId,
                AuditAction.RUN_FAILED,
                agentName + "@" + version,
                AuditResult.FAILURE,
                "智能体 " + agentName + " 运行失败: " + failure.getMessage());
    }

    /**
     * 解析已发布版本中的定义原文。
     *
     * @param published 已发布版本
     * @return 智能体定义
     * @throws IllegalStateException 定义非法时抛出
     */
    private static AgentSpec parse(AgentVersion published) {
        try {
            return AgentSpecParser.parse(published.specYaml());
        } catch (RuntimeException exception) {
            throw new IllegalStateException(
                    "智能体定义解析失败: " + published.agentName() + "@" + published.version()
                            + " —— " + exception.getMessage(),
                    exception);
        }
    }

    /**
     * 查询某名称的当前生效版本。
     *
     * <p><b>优先读注册中心的指针</b>：指针与注册中心是<b>同一份事实</b> ——
     * 回滚到 1.0.0 之后，这里给出的也是 1.0.0，
     * 而不是「版本登记顺序里的第一个未归档版本」。
     * 无指针时退化为「第一个未归档版本」（历史行为）。
     *
     * @param agentName 智能体名称
     * @return 当前生效版本；无生效版本时为空
     */
    private Optional<String> currentVersionOf(String agentName) {
        Optional<String> pointed = currentVersions.get(agentName);
        if (pointed.isPresent()) {
            return pointed;
        }
        return versionStore.listActive(agentName).stream()
                .filter(version -> !version.archived())
                .map(AgentVersion::version)
                .findFirst();
    }

    /**
     * 清除已装配的智能体缓存。
     *
     * <p>发布新版本后调用方应清除缓存 ——
     * 否则旧句柄仍指向旧版本。
     *
     * <p><b>为什么按结构化键精确匹配</b>：
     * 缓存键曾是字符串 {@code 名称@版本}，而智能体名称本身<b>可以包含 {@code @}</b>。
     * 两种朴素做法都会出错：
     * <ul>
     *   <li>{@code startsWith(name + "@")}：名称 {@code a} 会连带清掉
     *       {@code a@b} 的缓存 —— 一个智能体的发布误伤另一个；</li>
     *   <li>按<b>第一个</b> {@code @} 切分名称与版本：键 {@code a@b@1.0.0}
     *       被切成名称 {@code a}、版本 {@code b@1.0.0} ——
     *       同样误伤 {@code a@b}。</li>
     * </ul>
     * 根因是<b>字符串拼接的键本身就有歧义</b>：{@code (名称, 版本)} 到字符串的映射不是单射。
     * 因此本实现把键改成<b>结构化</b>的 {@link AssemblyKey}
     * （名称与版本分列两个分量），匹配时直接比较分量 ——
     * <b>不再需要任何字符串切分</b>，歧义从根上消失。
     *
     * @param agentName 智能体名称
     */
    @Override
    public void evict(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            return;
        }
        assembled.keySet().removeIf(key -> key.agentName().equals(agentName));
    }

    /**
     * 装配缓存的<b>结构化键</b> —— 名称与版本分列两个分量。
     *
     * <p><b>为什么不用字符串 {@code 名称@版本}</b>：
     * 字符串拼接的键<b>有歧义</b> —— 名称 {@code a@b} 与版本 {@code 1.0.0}
     * 拼出的键，与名称 {@code a} 与版本 {@code b@1.0.0} 拼出的键<b>完全相同</b>。
     * 只要名称允许包含 {@code @}，任何基于字符串切分的解析都不可靠。
     * 改成结构化键后，比较即比较分量，不再有解析这一步。
     *
     * @param agentName 智能体名称
     * @param version   版本号；可为空（表示按当前生效版本装配）
     */
    private record AssemblyKey(String agentName, String version) {
    }
}
