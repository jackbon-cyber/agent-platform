package io.github.itaudio.agentplatform.adapter;

import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 能力降级矩阵。
 *
 * <p>为能力契约全表（14 项）各给一个默认降级等级。当某能力所需的框架组件
 * 在当前 classpath 不可用时，相应能力被降级为 {@link Level#REDUCED} 或
 * {@link Level#UNAVAILABLE}，由 core 层在装配期据此拒绝或裁剪该能力。
 *
 * <p>能力标识全表以 {@link CapabilityConfigSchema#CAPABILITY_IDS} 为唯一来源，
 * 避免 adapter 与 spec 两侧出现两份会漂移的副本。
 */
public final class CapabilityDegradation {

    /** 能力降级等级。 */
    public enum Level {
        /** 能力完整可用。 */
        FULL,
        /** 能力部分可用，核心层应裁剪其非关键特性。 */
        REDUCED,
        /** 能力不可用，核心层应拒绝装配该能力。 */
        UNAVAILABLE
    }

    /** 默认降级矩阵：能力标识 → 降级等级。 */
    private static final Map<String, Level> DEFAULT_MATRIX = buildDefaultMatrix();

    /** 调用方覆盖的降级等级，仅接受契约内的能力标识。 */
    private final Map<String, Level> overrides;

    /**
     * 以默认降级矩阵创建。
     */
    public CapabilityDegradation() {
        this(Map.of());
    }

    /**
     * 以调用方覆盖创建。
     *
     * <p>覆盖项中不属于能力契约全表的标识会被忽略 ——
     * 拼写漂移的能力标识没有降级语义，忽略比静默接受更安全。
     *
     * @param overrides 覆盖项：能力标识 → 降级等级
     */
    public CapabilityDegradation(Map<String, Level> overrides) {
        Map<String, Level> accepted = new LinkedHashMap<>();
        if (overrides != null) {
            overrides.forEach((capabilityId, level) -> {
                if (capabilityId != null
                        && level != null
                        && CapabilityConfigSchema.CAPABILITY_IDS.contains(capabilityId)) {
                    accepted.put(capabilityId, level);
                }
            });
        }
        this.overrides = Collections.unmodifiableMap(accepted);
    }

    /**
     * 返回完整的降级矩阵。
     *
     * <p>以默认矩阵为底，叠加调用方覆盖项；覆盖项只影响契约内的能力标识。
     *
     * @return 能力标识 → 降级等级
     */
    public Map<String, Level> degradationMatrix() {
        Map<String, Level> matrix = new LinkedHashMap<>(DEFAULT_MATRIX);
        matrix.putAll(overrides);
        return Collections.unmodifiableMap(matrix);
    }

    /**
     * 返回指定能力的降级等级。
     *
     * @param capabilityId 能力标识
     * @return 降级等级；能力标识不在契约内时返回 {@link Level#UNAVAILABLE}
     */
    public Level levelOf(String capabilityId) {
        return degradationMatrix().getOrDefault(capabilityId, Level.UNAVAILABLE);
    }

    /**
     * 构造默认降级矩阵。
     *
     * <p>默认全部为 {@link Level#FULL}：能力是否真正可用，由装配期依据
     * classpath 上框架组件的实际存在情况再行下调。
     *
     * @return 默认降级矩阵
     */
    private static Map<String, Level> buildDefaultMatrix() {
        Map<String, Level> matrix = new LinkedHashMap<>();
        for (String capabilityId : CapabilityConfigSchema.CAPABILITY_IDS) {
            matrix.put(capabilityId, Level.FULL);
        }
        return Collections.unmodifiableMap(matrix);
    }
}
