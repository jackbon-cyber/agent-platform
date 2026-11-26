package io.github.itaudio.agentplatform.core.port;

import java.util.Locale;

/**
 * 部署单元 profile —— 把 17 层映射到若干个可独立部署的进程边界。
 *
 * <p><b>为什么「分层」与「部署单元」要分成两个概念</b>：
 * 分层回答「职责怎么切」，部署单元回答「进程怎么切」。
 * 这两者是<b>正交</b>的 —— 严格按 17 层开 15 个服务最忠实于架构，
 * 但多数企业养不起 15 个 AI 服务；而把 17 层全塞进一个服务，
 * 分层就退化成了包名约定，依赖方向不再受约束。
 * 分开之后，代码结构始终是 17 层，进程边界按企业规模选择。
 *
 * <p><b>为什么用枚举而不是配置文件</b>：
 * profile 的取值是一个<b>封闭集合</b> —— 它决定装配哪些端口实现。
 * 允许用户写任意字符串会引入「拼错了但没人发现」的可能，
 * 而错误的 profile 装配出的平台看起来是正常的，只是少了几层能力。
 * 枚举让拼错在编译期就暴露。
 *
 * <p>详见 ADR-0007「分层实现与部署单元是两个独立维度」。
 */
public enum DeploymentProfile {

    /**
     * 默认 profile —— 合并为四个部署单元。
     *
     * <p><b>为什么这四个</b>：
     * <ul>
     *   <li>{@code gateway}（第 1/2/7/9 层）—— 网关类可独立扩容与高可用</li>
     *   <li>{@code agent-runtime}（第 4/5/6 层）—— 智能体运行时流量敏感，单独扩容</li>
     *   <li>{@code platform-support}（第 12/13/14/15/16 层）—— 支撑类变化频率低，合并降低运维面</li>
     *   <li>{@code knowledge-memory}（第 10/11 层）—— 知识与记忆共享存储与索引</li>
     * </ul>
     */
    DEFAULT("默认部署单元", 4),

    /**
     * 逐层独立部署 —— 每层一个进程。
     *
     * <p>供有严格合规要求或已有平台的企业选择。
     * <b>本期仅保留架构前提</b>，完整装配配置顺延 ——
     * 逐层独立部署所需的配置矩阵与部署清单是更大的工程。
     */
    LAYER_BY_LAYER("逐层独立部署", 17);

    /** profile 描述。 */
    private final String description;

    /** 该 profile 覆盖的层数。 */
    private final int coveredLayerCount;

    /**
     * 以描述与层数构造。
     *
     * @param description        profile 描述
     * @param coveredLayerCount  覆盖的层数
     */
    DeploymentProfile(String description, int coveredLayerCount) {
        this.description = description;
        this.coveredLayerCount = coveredLayerCount;
    }

    /**
     * 取 profile 描述。
     *
     * @return 描述
     */
    public String description() {
        return description;
    }

    /**
     * 取该 profile 覆盖的层数。
     *
     * @return 层数
     */
    public int coveredLayerCount() {
        return coveredLayerCount;
    }

    /**
     * 判断本 profile 是否为逐层独立部署。
     *
     * @return 是逐层独立部署时为 {@code true}
     */
    public boolean layerByLayer() {
        return this == LAYER_BY_LAYER;
    }

    /**
     * 按标识解析 profile。
     *
     * @param value profile 标识；可为空，空时返回默认 profile
     * @return 解析结果
     * @throws IllegalArgumentException 标识非空但不匹配任何 profile 时抛出
     */
    public static DeploymentProfile fromValue(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT;
        }
        String normalized = value.trim().replace('-', '_').toUpperCase(Locale.ROOT);
        for (DeploymentProfile profile : values()) {
            if (profile.name().equals(normalized)) {
                return profile;
            }
        }
        throw new IllegalArgumentException(
                "未知的部署单元 profile: " + value + "（可选: default / layer-by-layer）");
    }
}
