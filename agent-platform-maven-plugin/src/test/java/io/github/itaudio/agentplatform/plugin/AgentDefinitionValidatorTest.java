package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
import io.github.itaudio.agentplatform.plugin.tool.Parameter;
import io.github.itaudio.agentplatform.plugin.tool.ParameterTypes;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code agent:validate} 的校验内核测试 —— 三类非法输入。
 *
 * <p>分别覆盖：结构非法 / 能力标识不可识别 / 工具方法签名与参数定义非法。
 */
class AgentDefinitionValidatorTest {

    /** 合法的定义 —— 含已知能力标识。 */
    private static final String VALID_SPEC = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: demo-agent
              version: 1.0.0
            model:
              provider: openai
              model: gpt-4.1
            sysPrompt: 你是一个演示智能体。
            capabilities:
              - id: memory.shortterm
              - id: permission
            tools:
              - id: query-order
                permissionPolicy: ALLOW
            """;

    /** 合法工具类。 */
    static class GoodTools {
        @AgentTool
        public String query(
                @Parameter(name = "id", type = ParameterTypes.STRING) String id) {
            return id;
        }
    }

    /** 非法工具类 —— 参数缺定义。 */
    static class BadTools {
        @AgentTool
        public String query(String id) {
            return id;
        }
    }

    @Test
    @DisplayName("合法定义零违规，能力集合被正确读出")
    void aValidDefinitionHasNoViolations() {
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(VALID_SPEC, List.of(GoodTools.class));

        assertThat(result.valid()).isTrue();
        assertThat(result.describe()).isEmpty();
        assertThat(result.spec().capabilities())
                .extracting(capability -> capability.id())
                .containsExactly("memory.shortterm", "permission");
    }

    @Test
    @DisplayName("第一类：结构非法（未知字段）被终止并定位到行列")
    void structurallyInvalidDefinitionIsRejectedWithPosition() {
        String invalid = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: demo-agent
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                sysPrompt: 你是一个演示智能体。
                unknownField: 这里写错了
                capabilities:
                  - id: memory.shortterm
                """;

        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(invalid, List.of());

        assertThat(result.valid()).isFalse();
        assertThat(result.describe())
                .as("错误必须指出未知字段及其位置")
                .anySatisfy(description ->
                        assertThat(description).contains("unknownField").contains("行"));
    }

    @Test
    @DisplayName("第一类：必填缺失被终止并指出字段路径")
    void missingRequiredFieldIsRejectedWithFieldPath() {
        String invalid = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: demo-agent
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: memory.shortterm
                """;

        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(invalid, List.of());

        assertThat(result.valid()).isFalse();
        assertThat(result.describe())
                .anySatisfy(description -> assertThat(description).contains("metadata.version"));
    }

    @Test
    @DisplayName("第一类：YAML 语法错误被终止并指出位置")
    void yamlSyntaxErrorIsRejectedWithPosition() {
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate("apiVersion: v1\nkind: [unclosed\n", List.of());

        assertThat(result.valid()).isFalse();
        assertThat(result.describe()).isNotEmpty();
    }

    @Test
    @DisplayName("第二类：能力标识不可识别被终止并列出允许取值")
    void unknownCapabilityIdIsRejectedWithAllowedSet() {
        String invalid = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: demo-agent
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: not.a.capability
                """;

        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(invalid, List.of());

        assertThat(result.valid()).isFalse();
        assertThat(result.describe())
                .as("错误必须指出不可识别的能力标识与允许取值集合")
                .anySatisfy(description -> assertThat(description)
                        .contains("not.a.capability")
                        .contains("能力标识不可识别")
                        .contains("memory.shortterm"));
    }

    @Test
    @DisplayName("工具标识不被误判为能力标识（tools 段落不参与能力检查）")
    void toolIdsAreNotMistakenForCapabilityIds() {
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(VALID_SPEC, List.of());

        assertThat(result.describe())
                .as("tools[].id 是工具标识，不是能力标识 —— 不得报「能力标识不可识别」")
                .noneSatisfy(description ->
                        assertThat(description).contains("query-order"));
    }

    @Test
    @DisplayName("第三类：工具方法签名与参数定义非法被终止并指明工具类与方法")
    void illegalToolSignatureIsRejectedWithClassAndMethod() {
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(VALID_SPEC, List.of(BadTools.class));

        assertThat(result.valid()).isFalse();
        assertThat(result.describe())
                .as("错误必须指出是哪个工具类、哪个方法")
                .anySatisfy(description -> assertThat(description)
                        .contains(BadTools.class.getName())
                        .contains("#query")
                        .contains("缺少参数定义"));
    }

    @Test
    @DisplayName("三类问题同时存在时被一并报出（不是遇到第一个就停）")
    void allThreeProblemKindsAreReportedTogether() {
        String invalid = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: demo-agent
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: not.a.capability
                """;

        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate(invalid, List.of(BadTools.class));

        assertThat(result.valid()).isFalse();
        assertThat(result.specViolations()).isNotEmpty();
        assertThat(result.toolViolations()).isNotEmpty();
    }

    @Test
    @DisplayName("校验内核与 YAML 解析入口的规则完全一致（无规则漂移）")
    void theValidatorSharesTheYamlParserRules() {
        String invalid = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: demo-agent
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                unexpected: 1
                """;

        List<String> viaPlugin = AgentDefinitionValidator.validate(invalid, List.of()).describe();
        List<String> viaParser =
                io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser.parseStrict(invalid)
                        .stream()
                        .map(violation -> violation.field() + ": " + violation.message())
                        .toList();

        assertThat(viaPlugin).hasSameSizeAs(viaParser);
        assertThat(viaPlugin.get(0)).contains("unexpected");
    }
    @Test
    @DisplayName("校验失败时不产出智能体定义（失败路径无部分结果）")
    void invalidDefinitionYieldsNoSpec() {
        AgentDefinitionValidator.ValidationResult result =
                AgentDefinitionValidator.validate("apiVersion: v1\nkind: Agent\n", List.of());

        assertThat(result.valid()).isFalse();
        assertThat(result.spec())
                .as("解析失败时不得产出部分定义")
                .isNull();
    }
}
