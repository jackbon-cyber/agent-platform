package io.github.itaudio.agentplatform.spi.skill;

/**
 * 候选技能 —— 等待扫描与审批的技能。
 *
 * <p><b>候选与可用技能的区分</b>：{@link SkillDescriptor} 是「仓库里有的技能」，
 * 本 record 是「等待晋升的技能」—— 它带治理状态。
 * 只有 {@link SkillCandidateStatus#APPROVED} 的候选才进入可用技能集。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型。
 *
 * @param descriptor 技能描述；不可为 {@code null}
 * @param status     治理状态；不可为 {@code null}
 */
public record SkillCandidate(SkillDescriptor descriptor, SkillCandidateStatus status) {

    /**
     * 规范化构造：校验必填字段。
     *
     * @throws IllegalArgumentException 任一字段非法时抛出
     */
    public SkillCandidate {
        if (descriptor == null) {
            throw new IllegalArgumentException("技能描述不能为空");
        }
        if (status == null) {
            throw new IllegalArgumentException("候选技能的治理状态不能为空");
        }
    }

    /**
     * 构造一个处于<b>待扫描</b>状态的候选。
     *
     * @param descriptor 技能描述；不可为 {@code null}
     * @return 候选技能
     */
    public static SkillCandidate pendingScan(SkillDescriptor descriptor) {
        return new SkillCandidate(descriptor, SkillCandidateStatus.PENDING_SCAN);
    }

    /**
     * 返回该候选的技能标识。
     *
     * @return 技能标识
     */
    public String skillId() {
        return descriptor.id();
    }

    /**
     * 返回该候选的来源标识。
     *
     * @return 来源标识
     */
    public String source() {
        return descriptor.source();
    }
}
