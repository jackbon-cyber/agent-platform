package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import io.github.itaudio.agentplatform.spi.capability.AgentCapability;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 配置键生效性守护 —— 防住「配置键进了 schema、进了 README，却从不改变任何行为」整类缺陷。
 *
 * <p><b>为什么需要这道守护</b>：
 * 这一缺陷形态已连续多轮被复审打回 —— 先后漏过
 * {@code permission.timeoutSeconds}（Task 4 遗留）、{@code memory.longterm.store}、
 * {@code memory.episodic.store}、{@code rag.generic.provider}、
 * {@code sandbox.artifactTargets}、{@code sandbox.idleTimeoutSeconds}。
 * 逐个人肉审查必然漏，因此改为自动化守护。
 *
 * <p><b>判定方式（可推演，不靠硬编码名单）</b>：
 * <ol>
 *   <li>遍历 {@link CapabilityConfigSchema#CAPABILITY_IDS}（契约全表 15 项）；</li>
 *   <li>用 {@link ImplementedCapabilities} 判定该标识<b>是否已有实现</b>；</li>
 *   <li>已实现 → 该能力在 schema 中登记的每个键，都必须出现在它的
 *       {@code EFFECTIVE_CONFIG_KEYS} 声明里（否则「登记了却从不生效」→ 违规）；</li>
 *   <li>已实现 → 该能力声明的每个键，都必须在 schema 中登记
 *       （否则「声明了却无处可配」→ 违规）；</li>
 *   <li>未实现 → 走「登记 ≠ 已实现」通道：该能力的键<b>不要求</b>有生效声明，
 *       但必须有另一道守护保证它们被文档诚实标注（见
 *       {@link #notYetImplementedCapabilityKeysMustBeDocumentedAsNotImplemented()}）。</li>
 * </ol>
 *
 * <p><b>为什么不用硬编码名单</b>：
 * 硬编码「哪些键是坏的」会退化成新的漂移源 ——
 * 新增一个键时没人会想到去改那张名单。
 * 本守护的输入全部来自 schema 与实现声明，<b>新增能力/新增键都会自动纳入</b>。
 */
class ConfigKeyEffectivenessGuardTest {

    /**
     * 本仓库已实现的能力标识集合 —— 守护的「已实现」判定来源。
     */
    private static final Map<String, Class<? extends AgentCapability>> IMPLEMENTED =
            ImplementedCapabilities.byCapabilityId();

    /**
     * 已实现能力的生效配置键声明 —— 守护的「生效」判定来源。
     */
    private static final Map<String, Set<String>> EFFECTIVE_KEYS =
            ImplementedCapabilities.effectiveConfigKeysByCapabilityId();

    /**
     * 已实现能力中「已登记但尚未生效」的配置键声明 —— 守护的「待生效」判定来源。
     *
     * <p><b>为什么需要这条通道</b>：契约全表与 schema 键表是<b>锁定</b>的
     * （15 项能力标识、键名逐字固定，不得增删改拼写）。
     * 但某个键可能因功能推迟而<b>暂时没有可生效的对象</b> ——
     * 例如 {@code mcp.server} 的两个超时键：服务端端点属 P3 未实现，
     * 没有服务端端点就没有被施加的那个超时。
     *
     * <p><b>「校验通过」不等于「生效」</b>：若把这类键算进生效集合，
     * 守护的键集合比对就会通过，而键实际上从不改变任何行为 ——
     * 正是 R-T5-5 要防的缺陷形态。
     * 因此这类键必须<b>单独声明</b>，并由本守护确保：
     * <ul>
     *   <li>它们确实在 schema 中登记（否则「待生效」是空口声明）；</li>
     *   <li>它们<b>不</b>出现在生效集合里（否则等于把没生效的键算成生效）；</li>
     *   <li>它们与生效集合<b>恰好</b>构成该能力的全部 schema 键
     *       （不漏、不重、不多）。</li>
     * </ul>
     */
    private static final Map<String, Set<String>> PENDING_KEYS =
            ImplementedCapabilities.pendingConfigKeysByCapabilityId();

    @Test
    @DisplayName("已实现能力的每个 schema 配置键都必须被声明为生效或待生效（登记了却无人认领 → 违规）")
    void everySchemaKeyOfAnImplementedCapabilityMustBeDeclaredEffective() {
        for (Map.Entry<String, Class<? extends AgentCapability>> entry : IMPLEMENTED.entrySet()) {
            String capabilityId = entry.getKey();
            Set<String> schemaKeys = schemaKeys(capabilityId);
            Set<String> declared = EFFECTIVE_KEYS.get(capabilityId);
            Set<String> pending = pendingKeys(capabilityId);

            assertThat(declared)
                    .as("能力 %s 的生效配置键声明必须存在", capabilityId)
                    .isNotNull();

            Set<String> missing = new LinkedHashSet<>(schemaKeys);
            missing.removeAll(declared);
            missing.removeAll(pending);

            assertThat(missing)
                    .as("能力 %s 在 schema 中登记了这些配置键，但实现既没声明它们生效、"
                            + "也没声明它们待生效 —— 用户配了却不会被读取，系统还不吭声。"
                            + "要么接线，要么把该键从 schema 摘除",
                            capabilityId)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("已实现能力声明的每个生效键都必须在 schema 中登记（声明了却无处可配 → 违规）")
    void everyDeclaredEffectiveKeyMustExistInTheSchema() {
        for (Map.Entry<String, Class<? extends AgentCapability>> entry : IMPLEMENTED.entrySet()) {
            String capabilityId = entry.getKey();
            Set<String> schemaKeys = schemaKeys(capabilityId);
            Set<String> declared = EFFECTIVE_KEYS.get(capabilityId);

            Set<String> extra = new LinkedHashSet<>(declared);
            extra.removeAll(schemaKeys);

            assertThat(extra)
                    .as("能力 %s 声明了这些生效配置键，但 schema 中没有登记 —— "
                            + "用户无法配置它，声明是空的", capabilityId)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("已实现能力的键集合必须与 schema 双向完全一致（逐字比对，不容忍任何一边多出）")
    void implementedCapabilitiesMustMatchTheSchemaExactly() {
        for (Map.Entry<String, Class<? extends AgentCapability>> entry : IMPLEMENTED.entrySet()) {
            String capabilityId = entry.getKey();
            Set<String> declared = EFFECTIVE_KEYS.get(capabilityId);
            Set<String> pending = pendingKeys(capabilityId);

            Set<String> union = new LinkedHashSet<>(declared);
            union.addAll(pending);

            assertThat(union)
                    .as("能力 %s 的生效键与待生效键合起来", capabilityId)
                    .containsExactlyInAnyOrderElementsOf(schemaKeys(capabilityId));
        }
    }

    @Test
    @DisplayName("待生效键不得同时被声明为生效（否则等于把没生效的键算成生效）")
    void pendingKeysMustNotAlsoBeDeclaredEffective() {
        for (Map.Entry<String, Class<? extends AgentCapability>> entry : IMPLEMENTED.entrySet()) {
            String capabilityId = entry.getKey();
            Set<String> declared = EFFECTIVE_KEYS.get(capabilityId);
            Set<String> pending = pendingKeys(capabilityId);

            Set<String> overlap = new LinkedHashSet<>(declared);
            overlap.retainAll(pending);

            assertThat(overlap)
                    .as("能力 %s 把这些键同时声明为生效与待生效 —— "
                            + "待生效意味着没有可生效的对象，与生效矛盾", capabilityId)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("待生效键必须在 schema 中登记（否则「待生效」是空口声明）")
    void everyPendingKeyMustExistInTheSchema() {
        for (Map.Entry<String, Class<? extends AgentCapability>> entry : IMPLEMENTED.entrySet()) {
            String capabilityId = entry.getKey();
            Set<String> schemaKeys = schemaKeys(capabilityId);
            Set<String> pending = pendingKeys(capabilityId);

            Set<String> extra = new LinkedHashSet<>(pending);
            extra.removeAll(schemaKeys);

            assertThat(extra)
                    .as("能力 %s 声明了这些待生效配置键，但 schema 中没有登记 —— "
                            + "该键根本无处可配，待生效的声明是空的", capabilityId)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("未实现能力的配置键必须被文档诚实标注为「尚未实现」（登记 ≠ 已实现）")
    void notYetImplementedCapabilityKeysMustBeDocumentedAsNotImplemented() {
        Set<String> notYetImplemented = ImplementedCapabilities.notYetImplementedCapabilityIds();

        assertThat(notYetImplemented)
                .as("契约全表为 15 项，其中未实现的部分必须落在「登记 ≠ 已实现」通道")
                .isNotEmpty();

        // 未实现能力不得被误登记进「已实现」清单。
        for (String capabilityId : notYetImplemented) {
            assertThat(IMPLEMENTED)
                    .as("能力 %s 既是未实现又出现在已实现清单里 —— 清单与实现不一致", capabilityId)
                    .doesNotContainKey(capabilityId);
        }
    }

    @Test
    @DisplayName("能力标识全表与已实现清单必须互补（15 项 = 已实现 + 未实现，无遗漏无重叠）")
    void implementedAndNotImplementedMustPartitionTheContractTable() {
        Set<String> all = CapabilityConfigSchema.CAPABILITY_IDS;
        Set<String> implemented = IMPLEMENTED.keySet();
        Set<String> notYetImplemented = ImplementedCapabilities.notYetImplementedCapabilityIds();

        assertThat(all).as("能力标识全表（契约，plan 锁定 15 项 —— 既有 14 项 + 新增 memory.mindstate）")
                .hasSize(15);
        assertThat(implemented).as("已实现能力").doesNotContainAnyElementsOf(notYetImplemented);
        assertThat(notYetImplemented).as("未实现能力").doesNotContainAnyElementsOf(implemented);

        Set<String> union = new LinkedHashSet<>(implemented);
        union.addAll(notYetImplemented);
        assertThat(union)
                .as("已实现与未实现必须恰好覆盖契约全表")
                .containsExactlyInAnyOrderElementsOf(all);
    }

    @Test
    @DisplayName("每个已实现能力都必须声明其生效配置键（新增能力漏声明 → 立即报出）")
    void everyImplementedCapabilityMustDeclareItsEffectiveConfigKeys() {
        for (Class<? extends AgentCapability> capabilityClass : IMPLEMENTED.values()) {
            assertThat(ImplementedCapabilities.readEffectiveConfigKeys(capabilityClass))
                    .as("能力 %s 必须声明生效配置键", capabilityClass.getName())
                    .isNotNull();
        }
    }

    /**
     * 返回指定能力在 schema 中登记的配置键集合。
     *
     * @param capabilityId 能力标识
     * @return 配置键集合
     */
    private static Set<String> schemaKeys(String capabilityId) {
        Set<String> keys = new LinkedHashSet<>();
        for (CapabilityConfigSchema.ConfigKey configKey :
                CapabilityConfigSchema.allowedKeys(capabilityId)) {
            keys.add(configKey.key());
        }
        return keys;
    }

    /**
     * 返回指定能力声明的「待生效」配置键集合。
     *
     * @param capabilityId 能力标识
     * @return 待生效键集合；未声明待生效键时返回空集合
     */
    private static Set<String> pendingKeys(String capabilityId) {
        Set<String> pending = PENDING_KEYS.get(capabilityId);
        return pending == null ? Set.of() : pending;
    }
}
