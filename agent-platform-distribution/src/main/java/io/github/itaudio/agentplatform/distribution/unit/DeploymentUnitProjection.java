package io.github.itaudio.agentplatform.distribution.unit;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 部署单元投影 —— 把「17 层」投影成「某个部署单元负责哪些层」。
 *
 * <p><b>为什么需要这个投影</b>：
 * 17 层是<b>架构分层</b>，部署单元是<b>打包决策</b>（ADR-0007）。
 * 两者的关系是「投影」而非「等同」——
 * 同一份 17 层代码，在默认 profile 下被切成 4 个单元，
 * 在逐层 profile 下被切成 17 个单元，但<b>行为必须一致</b>。
 * 投影把「这个单元管哪几层」显式化，
 * 于是「两种 profile 行为一致」这件事就有了可核对的依据：
 * 两者覆盖的层集合必须<b>并集等于全部 17 层</b>，
 * 且每一层在任一 profile 下都<b>恰好属于一个</b>部署单元。
 *
 * <p><b>为什么校验放在这里而不是测试里</b>：
 * 校验规则（层不重不漏）是<b>投影不变式</b>，
 * 属于被投影的性质。它一旦被破坏，症状是「某个能力在部署时无处安放」——
 * 离病因很远。放在生产代码里，任何调用投影的地方都会顺带得到保证。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型与 core 的层归属模型。
 */
public final class DeploymentUnitProjection {

    /** 全部层号。 */
    public static final List<Integer> ALL_LAYERS = List.of(
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17);

    /** 投影不可变。 */
    private final DeploymentProfile profile;

    /** 部署单元清单。 */
    private final List<DeploymentUnit> units;

    /** 层号 → 部署单元标识。 */
    private final Map<Integer, String> layerToUnit;

    /**
     * 以 profile 构造投影。
     *
     * @param profile 部署 profile；不可为 {@code null}
     * @throws IllegalArgumentException profile 为 {@code null} 时抛出
     * @throws IllegalStateException 层归属不满足「不重不漏」不变式时抛出
     */
    public DeploymentUnitProjection(DeploymentProfile profile) {
        if (profile == null) {
            throw new IllegalArgumentException("部署 profile 不能为空");
        }
        this.profile = profile;
        this.units = DeploymentUnit.unitsOf(profile);
        this.layerToUnit = DeploymentUnit.layerToUnitOf(profile);
        assertLayersCoveredExactlyOnce();
    }

    /**
     * 取当前 profile。
     *
     * @return 部署 profile
     */
    public DeploymentProfile profile() {
        return profile;
    }

    /**
     * 取部署单元清单。
     *
     * @return 部署单元清单（顺序稳定）
     */
    public List<DeploymentUnit> units() {
        return units;
    }

    /**
     * 取层号 → 部署单元标识的映射。
     *
     * @return 层归属映射
     */
    public Map<Integer, String> layerToUnit() {
        return layerToUnit;
    }

    /**
     * 取某部署单元负责的全部层号（独立部署 + 嵌入式）。
     *
     * @param unitId 部署单元标识
     * @return 层号清单；单元不存在时返回空列表
     */
    public List<Integer> layersOf(String unitId) {
        if (unitId == null || unitId.isBlank()) {
            return List.of();
        }
        for (DeploymentUnit unit : units) {
            if (unit.unitId().equals(unitId.trim())) {
                return unit.layerNumbers();
            }
        }
        return List.of();
    }

    /**
     * 取以库形式嵌入的层号清单（不独立成进程的层）。
     *
     * @return 嵌入式层号清单
     */
    public List<Integer> embeddedLayers() {
        List<Integer> embedded = new ArrayList<>();
        for (DeploymentUnit unit : units) {
            embedded.addAll(unit.embeddedLayers());
        }
        return List.copyOf(embedded);
    }

    /**
     * 取独立部署的层号清单。
     *
     * @return 独立部署层号清单
     */
    public List<Integer> deployedLayers() {
        List<Integer> deployed = new ArrayList<>();
        for (DeploymentUnit unit : units) {
            deployed.addAll(unit.deployedLayers());
        }
        return List.copyOf(deployed);
    }

    /**
     * 校验「每一层恰好归属一个部署单元」。
     *
     * <p><b>为什么「不重」比「不漏」更严重</b>：
     * 漏掉的层意味着该层的能力<b>无处安放</b> ——
     * 装配时它会落到某个不属于它的单元，或者干脆没人负责。
     * 重复归属意味着两层被塞进同一个单元 ——
     * 那与不分层的单进程部署没有区别，分层就退化成了包名约定。
     *
     * <p><b>为什么在构造期就失败</b>：
     * 投影是用来指导装配的。带着错误的投影去装配，
     * 装配出来的平台看起来正常，只是能力分布不对。
     * 构造期失败让人在「写代码」的时刻就知道层归属写错了。
     *
     * @throws IllegalStateException 层归属重复或缺失时抛出
     */
    private void assertLayersCoveredExactlyOnce() {
        Map<Integer, Integer> coverage = new LinkedHashMap<>();
        for (DeploymentUnit unit : units) {
            for (int layerNumber : unit.layerNumbers()) {
                Integer previous = coverage.putIfAbsent(layerNumber, 1);
                if (previous != null) {
                    coverage.put(layerNumber, previous + 1);
                }
            }
        }
        Set<Integer> duplicated = new LinkedHashSet<>();
        Set<Integer> missing = new LinkedHashSet<>(ALL_LAYERS);
        for (Map.Entry<Integer, Integer> entry : coverage.entrySet()) {
            if (entry.getValue() > 1) {
                duplicated.add(entry.getKey());
            }
            missing.remove(entry.getKey());
        }
        if (duplicated.isEmpty() && missing.isEmpty()) {
            return;
        }
        StringBuilder message = new StringBuilder("部署单元的层归属违反「不重不漏」不变式: ");
        if (!duplicated.isEmpty()) {
            message.append("重复归属的层 ").append(duplicated).append("；");
        }
        if (!missing.isEmpty()) {
            message.append("无人归属的层 ").append(missing).append("；");
        }
        message.append("（profile=").append(profile.name()).append("）");
        throw new IllegalStateException(message.toString());
    }

    /**
     * 构造默认 profile 的投影。
     *
     * @return 投影
     */
    public static DeploymentUnitProjection defaultProfile() {
        return new DeploymentUnitProjection(DeploymentProfile.DEFAULT);
    }

    /**
     * 构造逐层独立部署 profile 的投影。
     *
     * @return 投影
     */
    public static DeploymentUnitProjection layerByLayer() {
        return new DeploymentUnitProjection(DeploymentProfile.LAYER_BY_LAYER);
    }
}
