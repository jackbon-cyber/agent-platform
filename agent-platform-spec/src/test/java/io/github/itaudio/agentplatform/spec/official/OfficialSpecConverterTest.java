package io.github.itaudio.agentplatform.spec.official;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 官方格式（Markdown + YAML 前置元数据）互操作的守护。
 *
 * <p><b>覆盖的验收点</b>：
 * <ul>
 *   <li>7.2 —— 读取与转换；模型、提示词、工具清单、技能清单、工作区模式、
 *       迭代次数与上下文压缩策略<b>全部保留</b>；</li>
 *   <li>7.3 —— 失败路径：缺少必需描述字段时报错且<b>不产出部分结果</b>。</li>
 * </ul>
 */
class OfficialSpecConverterTest {

    /**
     * 一份含 YAML 前置元数据的完整 Markdown 声明。
     */
    private static final String OFFICIAL_MARKDOWN = """
            ---
            description: 一名客服助手
            model: gpt-4.1
            maxIters: 10
            tools:
              - knowledge-search
              - ticket-create
            skills:
              - refund-policy
              - escalation
            workspace:
              mode: shared
              path: /workspace
            compaction:
              triggerMessages: 40
              keepMessages: 10
            ---
            你是一名客服助手，负责解答产品问题。
            """;

    @Test
    @DisplayName("转换保留模型、提示词、工具清单、技能清单、工作区模式、迭代次数与压缩策略")
    void conversionPreservesEveryDeclaredItem() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.model().model()).isEqualTo("gpt-4.1");
        assertThat(converted.model().maxIterations()).isEqualTo(10);
        assertThat(converted.sysPrompt()).isEqualTo("你是一名客服助手，负责解答产品问题。");
        assertThat(converted.tools())
                .extracting(ToolSpec::id)
                .containsExactly("knowledge-search", "ticket-create");
        assertThat(converted.workspace().mode()).isEqualTo("shared");
        assertThat(converted.workspace().path()).isEqualTo("/workspace");
        assertThat(converted.compaction().triggerMessages()).isEqualTo(40);
        assertThat(converted.compaction().keepMessages()).isEqualTo(10);

        // 技能清单落在 skills 能力的 enabledSkills 配置上。
        CapabilitySpec skills = converted.capabilities().stream()
                .filter(capability -> "skills".equals(capability.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("转换结果必须声明 skills 能力"));
        assertThat(skills.config())
                .containsEntry("enabledSkills", List.of("refund-policy", "escalation"));
    }

    @Test
    @DisplayName("转换结果与原文语义等价 —— 逐项对照原文")
    void convertedResultIsSemanticallyEquivalentToTheSource() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.metadata().description()).isEqualTo(official.description());
        assertThat(converted.model().model()).isEqualTo(official.model());
        assertThat(converted.model().maxIterations()).isEqualTo(official.maxIters());
        assertThat(converted.tools()).hasSameSizeAs(official.tools());
        assertThat(converted.tools().get(0).id()).isEqualTo(official.tools().get(0));
        assertThat(converted.workspace().mode()).isEqualTo(official.workspaceMode());
        assertThat(converted.workspace().path()).isEqualTo(official.workspacePath());
        assertThat(converted.compaction().triggerMessages())
                .isEqualTo(official.compaction().triggerMessages());
        assertThat(converted.compaction().keepMessages())
                .isEqualTo(official.compaction().keepMessages());
        assertThat(converted.sysPrompt()).isEqualTo(official.inlineBody());
    }

    @Test
    @DisplayName("缺少必需描述字段时转换失败，且不产出部分结果")
    void missingDescriptionFailsWithoutPartialResult() {
        String markdown = """
                ---
                model: gpt-4.1
                maxIters: 10
                tools:
                  - knowledge-search
                ---
                你是一名客服助手。
                """;

        OfficialSpec official = OfficialSpecReader.read(markdown);

        assertThatThrownBy(() -> OfficialSpecConverter.convert(official))
                .isInstanceOf(OfficialSpecReader.OfficialSpecException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage())
                        .contains("description")
                        .contains("不产出部分结果"));
    }

    @Test
    @DisplayName("缺少描述字段时，转换在组装之前就失败 —— 不存在「半成品」")
    void failedConversionLeavesNoPartialState() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                model: gpt-4.1
                tools:
                  - knowledge-search
                ---
                正文
                """);

        // 转换入口的返回类型是 AgentSpec —— 失败时抛异常，调用方拿不到任何对象。
        // 这条断言把「失败路径不产出部分结果」钉在签名上：
        // 若实现改成「返回部分结果 + 错误列表」，本方法将无法编译通过。
        assertThatThrownBy(() -> OfficialSpecConverter.convert(official))
                .isInstanceOf(OfficialSpecReader.OfficialSpecException.class);
    }

    @Test
    @DisplayName("缺少 front matter 的文件被拒绝")
    void fileWithoutFrontMatterIsRejected(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("agent.md");
        Files.writeString(file, "# 标题\n\n正文", StandardCharsets.UTF_8);

        assertThatThrownBy(() -> OfficialSpecReader.read(file))
                .isInstanceOf(OfficialSpecReader.OfficialSpecException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage()).contains("---"));
    }

    @Test
    @DisplayName("front matter 缺少结束分隔符时被拒绝")
    void unterminatedFrontMatterIsRejected() {
        assertThatThrownBy(() -> OfficialSpecReader.read("""
                ---
                description: 缺少结束分隔符
                """))
                .isInstanceOf(OfficialSpecReader.OfficialSpecException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage()).contains("结束分隔符"));
    }

    @Test
    @DisplayName("从文件读取时名称缺省由文件名推导")
    void nameDefaultsToTheFileName(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("customer-service.md");
        Files.writeString(file, OFFICIAL_MARKDOWN, StandardCharsets.UTF_8);

        OfficialSpec official = OfficialSpecReader.read(file);

        assertThat(official.name()).isEqualTo("customer-service");
    }

    @Test
    @DisplayName("steps 与 maxIters 都写时 steps 优先")
    void stepsTakesPrecedenceOverMaxIters() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                description: 同时写了两个迭代字段
                model: gpt-4.1
                maxIters: 10
                steps: 20
                ---
                正文
                """);

        assertThat(official.maxIters()).isEqualTo(20);
    }

    @Test
    @DisplayName("声明了工作区路径时正文仍作为提示词保留 —— 转换不得丢弃任何一项")
    void workspacePathDoesNotDiscardThePrompt() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                description: 有工作区的声明
                model: gpt-4.1
                workspace:
                  mode: shared
                  path: /workspace
                ---
                你是一名客服助手。
                """);

        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.sysPrompt())
                .as("规格要求转换 SHALL 保留提示词 —— 工作区模式与提示词各归其位，互不吞并")
                .isEqualTo("你是一名客服助手。");
        assertThat(converted.workspace().path()).isEqualTo("/workspace");
    }

    @Test
    @DisplayName("未声明工作区时正文作为内联提示词")
    void bodyBecomesTheInlinePromptWithoutWorkspace() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                description: 无工作区的声明
                model: gpt-4.1
                ---
                你是一名客服助手。
                """);

        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.sysPrompt()).isEqualTo("你是一名客服助手。");
        assertThat(converted.workspace()).isNull();
    }

    @Test
    @DisplayName("转换结果能通过平台校验器的校验")
    void convertedSpecPassesThePlatformValidator() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(new io.github.itaudio.agentplatform.spec.SpecValidator().validate(converted))
                .as("转换结果必须是合法的平台定义 —— 否则它装不出来")
                .isEmpty();
    }

    @Test
    @DisplayName("转换结果与手写的平台 YAML 定义结构同构 —— 装配走同一条路径")
    void convertedSpecHasTheSameStructureAsAPlatformYamlDefinition() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        AgentSpec fromYaml = io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parse("""
                apiVersion: v1
                kind: Agent
                metadata:
                  name: unnamed-agent
                  version: 1.0.0
                  description: 一名客服助手
                model:
                  provider: default
                  model: gpt-4.1
                  maxIterations: 10
                sysPrompt: 你是一名客服助手，负责解答产品问题。
                capabilities:
                  - id: skills
                    config:
                      enabledSkills:
                        - refund-policy
                        - escalation
                tools:
                  - id: knowledge-search
                    permissionPolicy: ALLOW
                  - id: ticket-create
                    permissionPolicy: ALLOW
                workspace:
                  mode: shared
                  path: /workspace
                compaction:
                  triggerMessages: 40
                  keepMessages: 10
                """);

        assertThat(converted.capabilities()).isEqualTo(fromYaml.capabilities());
        assertThat(converted.tools()).isEqualTo(fromYaml.tools());
        assertThat(converted.workspace()).isEqualTo(fromYaml.workspace());
        assertThat(converted.compaction()).isEqualTo(fromYaml.compaction());
    }

    @Test
    @DisplayName("既无工具也无技能时不产生空的能力或工具声明")
    void minimalOfficialSpecProducesNoEmptyDeclarations() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                description: 最简声明
                model: gpt-4.1
                ---
                正文
                """);

        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.capabilities()).isEmpty();
        assertThat(converted.tools()).isEmpty();
    }

    @Test
    @DisplayName("前置元数据里的紧凑列表写法被正确解析")
    void inlineListNotationIsSupported() {
        OfficialSpec official = OfficialSpecReader.read("""
                ---
                description: 紧凑写法
                model: gpt-4.1
                tools: [a, b]
                skills: [s1]
                ---
                正文
                """);

        assertThat(official.tools()).containsExactly("a", "b");
        assertThat(official.skills()).containsExactly("s1");
    }

    @Test
    @DisplayName("转换器对 null 输入直接拒绝")
    void nullInputIsRejected() {
        assertThatThrownBy(() -> OfficialSpecConverter.convert(null))
                .isInstanceOf(OfficialSpecReader.OfficialSpecException.class);
    }

    @Test
    @DisplayName("工具权限策略在转换时统一取 ALLOW —— 转换不凭空造出拒绝语义")
    void toolPermissionPolicyDefaultsToAllow() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        assertThat(converted.tools()).allSatisfy(tool ->
                assertThat(tool.permissionPolicy()).isEqualTo("ALLOW"));
    }

    @Test
    @DisplayName("转换结果中的能力配置是普通 Map —— 不引入任何 YAML 库类型")
    void convertedCapabilityConfigIsAPlainMap() {
        OfficialSpec official = OfficialSpecReader.read(OFFICIAL_MARKDOWN);
        AgentSpec converted = OfficialSpecConverter.convert(official);

        Map<String, Object> config = converted.capabilities().get(0).config();
        assertThat(config).isInstanceOf(java.util.Map.class);
        for (Object value : config.values()) {
            assertThat(value.getClass().getName()).doesNotContain("snakeyaml");
        }
    }
}
