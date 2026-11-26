package io.github.itaudio.agentplatform.spi.skill;

/**
 * 技能描述 —— 平台可分发的技能资源。
 *
 * <p><b>技能是「带名称与描述的资源」</b>：spec 要求技能以资源形式存在，
 * 加载后 SHALL 具备<b>可供模型理解的能力描述</b> ——
 * 因此 {@link #name()} 与 {@link #description()} 是<b>必填</b>字段，
 * 缺一即视为非法技能资源。
 *
 * <p><b>来源标识是契约的一部分</b>：{@link #source()} 标明该技能来自哪个来源仓库，
 * 使「多来源加载」的结果<b>可回溯</b> —— 晋升记录、失败记录都要引用它。
 *
 * <p><b>零技术栈</b>：本 record 只用 JDK 类型 ——
 * 不出现 Git 客户端类型、JDBC 类型或任何 HTTP SDK 类型。
 *
 * @param id          技能标识；在<b>单个来源内</b>唯一，不可为空白
 * @param name        技能名称；不可为空白
 * @param description 技能描述；不可为空白 —— 模型据此理解该技能能做什么
 * @param content     技能内容（供模型执行的指令正文）；不可为 {@code null}，无正文时传空串
 * @param source      来源标识；不可为空白 —— 标明技能取自哪个来源仓库
 */
public record SkillDescriptor(
        String id,
        String name,
        String description,
        String content,
        String source) {

    /**
     * 规范化构造：校验必填字段并去除首尾空白。
     *
     * @throws IllegalArgumentException 任一必填字段非法时抛出
     */
    public SkillDescriptor {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("技能标识不能为空");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("技能名称不能为空");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("技能描述不能为空");
        }
        if (content == null) {
            throw new IllegalArgumentException("技能内容不能为空（无正文时传空串）");
        }
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("技能来源标识不能为空");
        }
        id = id.trim();
        name = name.trim();
        description = description.trim();
        content = content.trim();
        source = source.trim();
    }

    /**
     * 返回该技能在来源内唯一的复合标识 —— 来源与技能标识的组合。
     *
     * <p><b>为什么需要复合标识</b>：多来源加载时，
     * 不同来源可能存在<b>同名</b>的技能。筛选与去重都按<b>技能标识</b>进行
     * （启用清单 / 禁用清单说的是技能标识），
     * 而记录与追溯按<b>来源 + 标识</b>进行 ——
     * 否则两个来源的同名技能会在记录里互相覆盖。
     *
     * @return 复合标识
     */
    public String compositeId() {
        return source + ":" + id;
    }
}
