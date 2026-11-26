package io.github.itaudio.agentplatform.core.port;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 部署单元 —— 一个可独立部署、独立扩容的进程边界。
 *
 * <p><b>为什么部署单元是 17 层的「投影」而不是另一套分层</b>：
 * 一旦引入第二套分层，就会出现「这个类属于哪一层」与「这个类属于哪个部署单元」
 * 两个问题，而后者是可以从前者推导出来的 ——
 * 多一个需要回答的问题，就多一处可能答错的地方。
 * 因此部署单元只声明「哪些层归我」，不重新定义职责。
 *
 * <p><b>为什么区分「独立部署」与「嵌入式」两种归属</b>：
 * 17 层里有一部分是<b>外部组件的客户端</b> —— 第 3 层（消息队列）与
 * 第 8 层（模型）本身不是服务，而是连接外部基础设施的适配器代码。
 * 它们没有独立的进程边界，而是作为库<b>嵌入</b>到使用它们的部署单元里。
 * 若强行给它们各开一个「部署单元」，产出的就是一个只有几行转发代码的进程 ——
 * 增加运维负担，却不增加任何隔离收益。
 *
 * <p>因此层归属有两种：{@code deployedLayers}（本单元独立部署该层）与
 * {@code embeddedLayers}（该层以库的形式嵌入本单元）。
 */
public final class DeploymentUnit {

    /** 部署单元标识 —— 网关类。 */
    public static final String GATEWAY = "gateway";

    /** 部署单元标识 —— 智能体运行时。 */
    public static final String AGENT_RUNTIME = "agent-runtime";

    /** 部署单元标识 —— 平台支撑类。 */
    public static final String PLATFORM_SUPPORT = "platform-support";

    /** 部署单元标识 —— 知识与记忆。 */
    public static final String KNOWLEDGE_MEMORY = "knowledge-memory";

    /**
     * 嵌入式层号 —— 以库的形式嵌入部署单元，不独立成进程。
     *
     * <p><b>为什么第 3 层与第 8 层是嵌入式的</b>：
     * 它们分别是消息队列与模型的<b>客户端适配器</b>。
     * 独立部署一个「消息队列客户端」进程没有隔离收益，
     * 却要多一套部署、监控与网络策略。
     */
    public static final List<Integer> EMBEDDED_LAYERS = List.of(3, 8);

    /** 部署单元标识。 */
    private final String unitId;

    /** 部署单元名称。 */
    private final String unitName;

    /** 本单元独立部署的层号。 */
    private final List<Integer> deployedLayers;

    /** 以库形式嵌入本单元的层号。 */
    private final List<Integer> embeddedLayers;

    /**
     * 以标识、名称与层归属构造。
     *
     * @param unitId         部署单元标识
     * @param unitName       部署单元名称
     * @param deployedLayers 本单元独立部署的层号
     * @param embeddedLayers 以库形式嵌入本单元的层号
     * @throws IllegalArgumentException 标识非法或两类层归属均为空时抛出
     */
    public DeploymentUnit(
            String unitId,
            String unitName,
            List<Integer> deployedLayers,
            List<Integer> embeddedLayers) {
        if (unitId == null || unitId.isBlank()) {
            throw new IllegalArgumentException("部署单元标识不能为空");
        }
        List<Integer> deployed = deployedLayers == null ? List.of() : List.copyOf(deployedLayers);
        List<Integer> embedded = embeddedLayers == null ? List.of() : List.copyOf(embeddedLayers);
        if (deployed.isEmpty() && embedded.isEmpty()) {
            throw new IllegalArgumentException("部署单元必须至少归属一层");
        }
        this.unitId = unitId.trim();
        this.unitName = unitName == null || unitName.isBlank() ? unitId.trim() : unitName.trim();
        this.deployedLayers = deployed;
        this.embeddedLayers = embedded;
    }

    /**
     * 取部署单元标识。
     *
     * @return 标识
     */
    public String unitId() {
        return unitId;
    }

    /**
     * 取部署单元名称。
     *
     * @return 名称
     */
    public String unitName() {
        return unitName;
    }

    /**
     * 取本单元独立部署的层号。
     *
     * @return 层号清单
     */
    public List<Integer> deployedLayers() {
        return deployedLayers;
    }

    /**
     * 取以库形式嵌入本单元的层号。
     *
     * @return 层号清单
     */
    public List<Integer> embeddedLayers() {
        return embeddedLayers;
    }

    /**
     * 取本单元归属的全部层号（独立部署 + 嵌入式）。
     *
     * @return 层号清单
     */
    public List<Integer> layerNumbers() {
        List<Integer> all = new ArrayList<>(deployedLayers);
        all.addAll(embeddedLayers);
        return List.copyOf(all);
    }

    /**
     * 判断某层是否归本单元。
     *
     * @param layerNumber 层号
     * @return 归本单元时为 {@code true}
     */
    public boolean covers(int layerNumber) {
        return layerNumbers().contains(layerNumber);
    }

    /**
     * 按 profile 解析出部署单元清单。
     *
     * <p><b>为什么默认 profile 返回四个单元而不是逐层</b>：
     * 默认 profile 面向「多数企业」的部署现实 ——
     * 运维团队规模通常撑不起 17 个独立进程。
     * 逐层 profile 面向有严格合规要求或已有平台的企业。
     *
     * @param profile 部署 profile；不可为 {@code null}
     * @return 部署单元清单（顺序稳定）
     * @throws IllegalArgumentException profile 为 {@code null} 时抛出
     */
    public static List<DeploymentUnit> unitsOf(DeploymentProfile profile) {
        if (profile == null) {
            throw new IllegalArgumentException("部署 profile 不能为空");
        }
        List<DeploymentUnit> units = new ArrayList<>();
        if (profile.layerByLayer()) {
            for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
                // 嵌入式层在逐层 profile 下也不独立成进程 ——
                // 否则「逐层」会退化成 17 个只有转发代码的进程。
                boolean embedded = EMBEDDED_LAYERS.contains(layerNumber);
                units.add(new DeploymentUnit(
                        "layer-" + layerNumber,
                        "第 " + layerNumber + " 层",
                        embedded ? List.of() : List.of(layerNumber),
                        embedded ? List.of(layerNumber) : List.of()));
            }
            return List.copyOf(units);
        }
        units.add(new DeploymentUnit(
                GATEWAY, "网关与接入", List.of(1, 2, 7, 9), List.of(8)));
        units.add(new DeploymentUnit(
                AGENT_RUNTIME, "智能体运行时", List.of(4, 5, 6), List.of(3)));
        units.add(new DeploymentUnit(
                PLATFORM_SUPPORT, "平台支撑", List.of(12, 13, 14, 15, 16, 17), List.of()));
        units.add(new DeploymentUnit(
                KNOWLEDGE_MEMORY, "知识与记忆", List.of(10, 11), List.of()));
        return List.copyOf(units);
    }

    /**
     * 按 profile 解析出「层号 → 部署单元」的映射。
     *
     * @param profile 部署 profile；不可为 {@code null}
     * @return 层号 → 部署单元标识的映射
     */
    public static Map<Integer, String> layerToUnitOf(DeploymentProfile profile) {
        Map<Integer, String> mapping = new LinkedHashMap<>();
        for (DeploymentUnit unit : unitsOf(profile)) {
            for (int layerNumber : unit.layerNumbers()) {
                mapping.put(layerNumber, unit.unitId());
            }
        }
        return Map.copyOf(mapping);
    }
}
