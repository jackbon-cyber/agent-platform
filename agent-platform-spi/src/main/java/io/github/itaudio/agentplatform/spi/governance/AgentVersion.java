package io.github.itaudio.agentplatform.spi.governance;

import java.time.Instant;

/**
 * 智能体版本实体 —— 某智能体的一个已登记版本。
 *
 * <p><b>同名称多版本共存</b>：版本以 {@code (tenantId, agentName, version)} 为唯一键，
 * 发布新版本不会覆盖旧版本 —— 旧版本始终可查，这是回滚的前提。
 *
 * <p><b>当前生效版本</b>记录在智能体定义上（{@code currentVersion}），
 * 而本实体只描述"这个版本是什么" —— 因此回滚只是改定义上的指针，
 * 旧版本实体<b>原封不动</b>保留。
 *
 * @param tenantId      租户标识
 * @param agentName     智能体名称
 * @param version       版本号
 * @param specYaml      智能体定义（YAML 原文）
 * @param publishedBy   发布者主体标识
 * @param publishedAt   发布时刻
 * @param archived      是否已归档
 */
public record AgentVersion(
        String tenantId,
        String agentName,
        String version,
        String specYaml,
        String publishedBy,
        Instant publishedAt,
        boolean archived) {

    /**
     * 构造并校验版本实体。
     *
     * @param tenantId    租户标识
     * @param agentName   智能体名称
     * @param version     版本号
     * @param specYaml    智能体定义原文
     * @param publishedBy 发布者主体标识
     * @param publishedAt 发布时刻
     * @param archived    是否已归档
     * @throws IllegalArgumentException 必填项缺失时抛出
     */
    public AgentVersion {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("租户标识不能为空");
        }
        if (agentName == null || agentName.isBlank()) {
            throw new IllegalArgumentException("智能体名称不能为空");
        }
        if (version == null || version.isBlank()) {
            throw new IllegalArgumentException("版本号不能为空");
        }
        if (specYaml == null) {
            throw new IllegalArgumentException("智能体定义原文不能为空");
        }
        if (publishedBy == null || publishedBy.isBlank()) {
            throw new IllegalArgumentException("发布者主体标识不能为空");
        }
        if (publishedAt == null) {
            throw new IllegalArgumentException("发布时刻不能为空");
        }
    }

    /**
     * 产出一个归档副本。
     *
     * @return 归档后的版本实体
     */
    public AgentVersion archivedCopy() {
        return new AgentVersion(
                tenantId, agentName, version, specYaml, publishedBy, publishedAt, true);
    }
}
