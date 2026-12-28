package io.github.itaudio.agentplatform.spec.official;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.CompactionSpec;
import io.github.itaudio.agentplatform.spec.Metadata;
import io.github.itaudio.agentplatform.spec.ModelSpec;
import io.github.itaudio.agentplatform.spec.SessionPolicy;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import io.github.itaudio.agentplatform.spec.WorkspaceSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 既有格式声明 → 平台统一格式定义的转换器。
 *
 * <p><b>语义等价</b>：转换 SHALL 保留既有声明中的
 * 模型、提示词、工具清单、技能清单、工作区模式、迭代次数与上下文压缩策略。
 * 本类逐项落位，不丢弃任何一项。
 *
 * <p><b>失败路径无残留</b>：缺少必需描述字段时抛
 * {@link OfficialSpecReader.OfficialSpecException}，
 * <b>不产出任何部分结果</b> ——
 * 转换是「要么产出完整定义，要么什么都不产出」，不存在半成品。
 *
 * <p><b>技能清单的落位</b>：既有格式的 {@code skills} 表达的是
 * 「启用哪些技能」，对应平台 {@code skills} 能力的
 * {@code enabledSkills} 配置键 ——
 * 即转换产出的定义声明了 {@code skills} 能力并把清单写进该配置。
 * 这样转换结果与手写的平台 YAML 定义<b>结构一致</b>，
 * 装配时走的是同一条能力装配路径。
 *
 * <p><b>工具清单的落位</b>：既有格式只给工具名，不给权限策略；
 * 转换时统一取 {@code ALLOW} ——
 * 平台定义的工具权限策略在装配期才与 {@code permission} 能力协同，
 * 此处不得凭空造出「拒绝」语义。
 *
 * <p><b>零框架依赖</b>：只使用 JDK 类型。
 */
public final class OfficialSpecConverter {

    /** 既有格式缺省的能力标识：技能。 */
    private static final String SKILLS_CAPABILITY_ID = "skills";

    /** {@code skills} 能力的「启用技能清单」配置键 —— 与 {@code SkillCapability} 逐字一致。 */
    private static final String CONFIG_ENABLED_SKILLS = "enabledSkills";

    /** 转换时赋予工具的缺省权限策略。 */
    private static final String DEFAULT_TOOL_POLICY = "ALLOW";

    /** 转换时赋予模型的缺省供应商标识。 */
    private static final String DEFAULT_PROVIDER = "default";

    /** 转换产出定义的版本号。 */
    private static final String CONVERTED_VERSION = "1.0.0";

    private OfficialSpecConverter() {
    }

    /**
     * 把既有格式声明转换为平台统一格式定义。
     *
     * @param official 既有格式声明
     * @return 平台统一格式定义
     * @throws OfficialSpecReader.OfficialSpecException 缺少必需描述字段时抛出；
     *         此时<b>不产出任何部分结果</b>
     */
    public static AgentSpec convert(OfficialSpec official) {
        if (official == null) {
            throw new OfficialSpecReader.OfficialSpecException("既有格式声明不能为空");
        }
        // ① 必需字段检查 —— 在做任何组装之前。
        //    先检查再组装，是「失败路径不产出部分结果」的实现方式：
        //    少一个字段就不会开始组装，谈不上留下半成品。
        if (isBlank(official.description())) {
            throw new OfficialSpecReader.OfficialSpecException(
                    "既有格式声明缺少必需的描述字段（description）—— 转换失败，不产出部分结果");
        }

        // ② 身份元数据
        Metadata metadata = new Metadata(
                isBlank(official.name()) ? "unnamed-agent" : official.name(),
                CONVERTED_VERSION,
                official.description(),
                null);

        // ③ 模型配置 —— 模型标识与迭代次数
        ModelSpec model = new ModelSpec(
                DEFAULT_PROVIDER,
                official.model(),
                Map.of(),
                null,
                Map.of(),
                official.maxIters(),
                null);

        // ④ 工具清单
        List<ToolSpec> tools = new ArrayList<>();
        for (String toolId : official.tools()) {
            tools.add(new ToolSpec(toolId, DEFAULT_TOOL_POLICY, Map.of()));
        }

        // ⑤ 技能清单 —— 落为 skills 能力的 enabledSkills 配置
        List<CapabilitySpec> capabilities = new ArrayList<>();
        if (!official.skills().isEmpty()) {
            Map<String, Object> skillConfig = new LinkedHashMap<>();
            skillConfig.put(CONFIG_ENABLED_SKILLS, official.skills());
            capabilities.add(new CapabilitySpec(SKILLS_CAPABILITY_ID, skillConfig));
        }

        // ⑥ 工作区模式与路径
        WorkspaceSpec workspace = null;
        if (!isBlank(official.workspaceMode()) || !isBlank(official.workspacePath())) {
            workspace = new WorkspaceSpec(official.workspaceMode(), official.workspacePath());
        }

        // ⑦ 上下文压缩策略
        CompactionSpec compaction = null;
        if (official.compaction() != null) {
            compaction = new CompactionSpec(
                    official.compaction().triggerMessages(),
                    official.compaction().keepMessages(),
                    official.compaction().triggerTokens(),
                    official.compaction().keepRecentUserMessages());
        }

        // ⑧ 提示词 —— 正文原样保留为内联系统提示词。
        //
        // <b>为什么无条件保留</b>：规格要求
        // 「转换 SHALL 保留声明中的模型、<b>提示词</b>、工具清单、技能清单、
        // 工作区模式、迭代次数与上下文压缩策略」。
        // 「工作区声明了路径就不再当提示词」是一种<b>丢弃</b>：
        // 它会让转换结果与原文<b>语义不等价</b>，
        // 而互操作验收要的正是等价。因此工作区模式与提示词
        // <b>各归其位、互不吞并</b>。
        String sysPrompt = official.inlineBody();

        return new AgentSpec(
                "v1",
                "Agent",
                metadata,
                model,
                sysPrompt,
                List.copyOf(capabilities),
                List.copyOf(tools),
                List.of(),
                List.of(),
                SessionPolicy.defaults(),
                workspace,
                compaction);
    }

    /**
     * 判断字符串是否为 {@code null} 或空白。
     *
     * @param value 字符串
     * @return 是否为空白
     */
    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}