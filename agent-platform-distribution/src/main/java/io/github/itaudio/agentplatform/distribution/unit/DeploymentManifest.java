package io.github.itaudio.agentplatform.distribution.unit;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 部署清单 —— 描述「一个 profile 下要部署哪些进程、每个进程是什么角色」。
 *
 * <p><b>为什么需要清单而不是只列部署单元</b>：
 * 「有哪几个部署单元」回答的是<b>架构</b>问题；
 * 「要起几个进程、每个进程的职责是什么、依赖谁」回答的是<b>运维</b>问题。
 * 运维要的是后者 —— 它可以直接翻译成 docker-compose 的服务列表、
 * k8s 的 Deployment 清单或 systemd 的 unit 文件。
 *
 * <p><b>为什么默认 profile 只有一个进程</b>：
 * 默认 profile 把 17 层合并为四个部署单元，但四个部署单元
 * <b>不必等于四个进程</b> ——
 * 多数企业第一次部署时，先用一个进程把四个单元都带上，
 * 验证链路跑通后再按需拆分。
 * 因此清单里区分「部署单元」（架构角色）与「进程」（运行实例）。
 *
 * <p><b>零技术栈</b>：本类只用 JDK 类型。
 */
public final class DeploymentManifest {

    /** 部署清单。 */
    private final DeploymentProfile profile;

    /** 进程标识 → 该进程承载的部署单元标识清单。 */
    private final Map<String, List<String>> processes;

    /**
     * 以 profile 与进程编排构造清单。
     *
     * @param profile   部署 profile；不可为 {@code null}
     * @param processes 进程标识 → 承载的部署单元标识清单；不可为 {@code null}
     * @throws IllegalArgumentException 参数非法时抛出
     * @throws IllegalStateException 有部署单元未被任何进程承载时抛出
     */
    public DeploymentManifest(
            DeploymentProfile profile, Map<String, List<String>> processes) {
        if (profile == null) {
            throw new IllegalArgumentException("部署 profile 不能为空");
        }
        if (processes == null || processes.isEmpty()) {
            throw new IllegalArgumentException("进程编排不能为空");
        }
        this.profile = profile;
        this.processes = Map.copyOf(processes);
        assertEveryUnitIsHosted();
    }

    /**
     * 取部署 profile。
     *
     * @return 部署 profile
     */
    public DeploymentProfile profile() {
        return profile;
    }

    /**
     * 取进程编排。
     *
     * @return 进程标识 → 承载的部署单元标识清单
     */
    public Map<String, List<String>> processes() {
        return processes;
    }

    /**
     * 取部署单元清单。
     *
     * @return 部署单元清单
     */
    public List<DeploymentUnit> units() {
        return DeploymentUnit.unitsOf(profile);
    }

    /**
     * 取某个进程承载的部署单元清单。
     *
     * @param processId 进程标识
     * @return 部署单元标识清单；进程不存在时返回空列表
     */
    public List<String> unitsOfProcess(String processId) {
        if (processId == null || processId.isBlank()) {
            return List.of();
        }
        return processes.getOrDefault(processId.trim(), List.of());
    }

    /**
     * 取承载某个部署单元的进程标识。
     *
     * @param unitId 部署单元标识
     * @return 进程标识；单元不存在时返回空串
     */
    public String processHosting(String unitId) {
        if (unitId == null || unitId.isBlank()) {
            return "";
        }
        for (Map.Entry<String, List<String>> entry : processes.entrySet()) {
            if (entry.getValue().contains(unitId.trim())) {
                return entry.getKey();
            }
        }
        return "";
    }

    /**
     * 校验「每个部署单元都被某个进程承载」。
     *
     * <p><b>为什么这条不变式重要</b>：
     * 一个没人承载的部署单元意味着「这一层在本次部署里不存在」。
     * 平台照样能启动、接口照样能通，只是少了几层能力 ——
     * 这类问题不会以报错的形式暴露，只会在业务方用到底层能力时才被发现。
     * 装配期失败能让问题在部署那一刻就暴露。
     *
     * @throws IllegalStateException 有部署单元未被承载时抛出
     */
    private void assertEveryUnitIsHosted() {
        List<String> hosted = new ArrayList<>();
        for (List<String> unitIds : processes.values()) {
            hosted.addAll(unitIds);
        }
        List<String> missing = new ArrayList<>();
        for (DeploymentUnit unit : units()) {
            if (!hosted.contains(unit.unitId())) {
                missing.add(unit.unitId());
            }
        }
        if (missing.isEmpty()) {
            return;
        }
        throw new IllegalStateException(
                "以下部署单元没有任何进程承载: " + missing
                        + "（每个部署单元都必须被某个进程承载，否则该层在本次部署中不存在）");
    }

    /**
     * 构造默认 profile 的清单 —— 四个部署单元由单个进程承载。
     *
     * <p><b>为什么默认是单进程</b>：
     * 多数企业第一次部署时，一个进程把四个单元都带上最省事 ——
     * 链路先跑通，再按实际负载拆分。拆分只是改这里的进程编排。
     *
     * @return 部署清单
     */
    public static DeploymentManifest defaultSingleProcess() {
        List<String> allUnits = List.of(
                DeploymentUnit.GATEWAY,
                DeploymentUnit.AGENT_RUNTIME,
                DeploymentUnit.PLATFORM_SUPPORT,
                DeploymentUnit.KNOWLEDGE_MEMORY);
        Map<String, List<String>> processes = new LinkedHashMap<>();
        processes.put("agent-platform", allUnits);
        return new DeploymentManifest(DeploymentProfile.DEFAULT, processes);
    }

    /**
     * 构造逐层 profile 的清单 —— 每层一个进程。
     *
     * @return 部署清单
     */
    public static DeploymentManifest layerByLayerProcesses() {
        Map<String, List<String>> processes = new LinkedHashMap<>();
        for (DeploymentUnit unit : DeploymentUnit.unitsOf(DeploymentProfile.LAYER_BY_LAYER)) {
            processes.put(unit.unitId(), List.of(unit.unitId()));
        }
        return new DeploymentManifest(DeploymentProfile.LAYER_BY_LAYER, processes);
    }

    /**
     * 构造默认 profile 的清单 —— 四个部署单元各一个进程。
     *
     * @return 部署清单
     */
    public static DeploymentManifest defaultFourProcesses() {
        Map<String, List<String>> processes = new LinkedHashMap<>();
        for (DeploymentUnit unit : DeploymentUnit.unitsOf(DeploymentProfile.DEFAULT)) {
            processes.put(unit.unitId(), List.of(unit.unitId()));
        }
        return new DeploymentManifest(DeploymentProfile.DEFAULT, processes);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DeploymentManifest manifest)) {
            return false;
        }
        return profile == manifest.profile && processes.equals(manifest.processes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(profile, processes);
    }
}
