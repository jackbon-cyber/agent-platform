package io.github.itaudio.agentplatform.spec.yaml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.SpecViolation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * YAML 严格解析的守护。
 *
 * <p><b>覆盖的验收点</b>：
 * <ul>
 *   <li>7.1 —— YAML 解析与严格字段校验；未知字段报错并<b>定位到行列</b>；</li>
 *   <li>契约层与序列化库无关 —— 公开签名不暴露 YAML 库类型。</li>
 * </ul>
 *
 * <p><b>反证测试</b>：{@link #unknownFieldIsRejectedWithLineAndColumn()} 等断言
 * 在移除「未知字段检测」后必然失败（因为那样 YAML 会被静默接受）。
 */
class AgentSpecParserTest {

    /**
     * 一份完整的合法 YAML 定义。
     */
    private static final String VALID_YAML = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: customer-service
              version: 1.0.0
              description: 客户服务智能体
              owner: platform-team
            model:
              provider: openai
              model: gpt-4.1
              parameters:
                temperature: 0.2
              fallbackModel: gpt-4.1-mini
              samplingParams:
                topP: 0.9
              maxIterations: 10
              executionTimeout: 60000
            sysPrompt: 你是一名客户服务助手
            capabilities:
              - id: memory.shortterm
                config:
                  maxMessages: 20
              - id: skills
                config:
                  enabledSkills:
                    - refund-policy
            tools:
              - id: knowledge-search
                permissionPolicy: ALLOW
            integrations:
              - id: mcp-primary
                type: mcp
                endpoint: https://mcp.example.com
                enabled: true
                config:
                  transport: SSE
            subAgents:
              - name: researcher
                description: 检索子智能体
                ref: research@1.2.0
                capabilities:
                  - rag.generic
            sessionPolicy:
              timeout: 300000
              maxTurns: 20
              historyWindow: 10
              persistent: false
            workspace:
              mode: shared
              path: /workspace
            compaction:
              triggerMessages: 40
              keepMessages: 10
            """;

    @Test
    @DisplayName("合法 YAML 解析成功，各字段值与原文一致")
    void parsesAValidDefinition() {
        AgentSpec spec = AgentSpecParser.parse(VALID_YAML);

        assertThat(spec.apiVersion()).isEqualTo("v1");
        assertThat(spec.kind()).isEqualTo("Agent");
        assertThat(spec.metadata().name()).isEqualTo("customer-service");
        assertThat(spec.metadata().version()).isEqualTo("1.0.0");
        assertThat(spec.metadata().description()).isEqualTo("客户服务智能体");
        assertThat(spec.metadata().owner()).isEqualTo("platform-team");
        assertThat(spec.model().provider()).isEqualTo("openai");
        assertThat(spec.model().model()).isEqualTo("gpt-4.1");
        assertThat(spec.model().parameters()).containsEntry("temperature", 0.2d);
        assertThat(spec.model().fallbackModel()).isEqualTo("gpt-4.1-mini");
        assertThat(spec.model().samplingParams()).containsEntry("topP", 0.9d);
        assertThat(spec.model().maxIterations()).isEqualTo(10);
        assertThat(spec.model().executionTimeout()).isEqualTo(60_000L);
        assertThat(spec.sysPrompt()).isEqualTo("你是一名客户服务助手");
        assertThat(spec.capabilities()).hasSize(2);
        assertThat(spec.capabilities().get(0).id()).isEqualTo("memory.shortterm");
        assertThat(spec.capabilities().get(0).config()).containsEntry("maxMessages", 20);
        assertThat(spec.capabilities().get(1).config())
                .containsEntry("enabledSkills", List.of("refund-policy"));
        assertThat(spec.tools()).hasSize(1);
        assertThat(spec.tools().get(0).id()).isEqualTo("knowledge-search");
        assertThat(spec.tools().get(0).permissionPolicy()).isEqualTo("ALLOW");
        assertThat(spec.integrations()).hasSize(1);
        assertThat(spec.integrations().get(0).id()).isEqualTo("mcp-primary");
        assertThat(spec.integrations().get(0).enabled()).isTrue();
        assertThat(spec.subAgents()).hasSize(1);
        assertThat(spec.subAgents().get(0).ref()).isEqualTo("research@1.2.0");
        assertThat(spec.sessionPolicy().maxTurns()).isEqualTo(20);
        assertThat(spec.workspace().mode()).isEqualTo("shared");
        assertThat(spec.workspace().path()).isEqualTo("/workspace");
        assertThat(spec.compaction().triggerMessages()).isEqualTo(40);
        assertThat(spec.compaction().keepMessages()).isEqualTo(10);
    }

    @Test
    @DisplayName("未知字段被拒绝，且错误同时给出字段名、行号与列号")
    void unknownFieldIsRejectedWithLineAndColumn() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                  unexpectedField: true
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> {
                    SpecParseException exception = (SpecParseException) thrown;
                    assertThat(exception.violations())
                            .as("未知字段必须被拒绝并报出")
                            .anySatisfy(violation -> {
                                assertThat(violation.field()).isEqualTo("model.unexpectedField");
                                assertThat(violation.message()).contains("unexpectedField");
                                assertThat(violation.line())
                                        .as("必须定位到行号")
                                        .isNotNull().isPositive();
                                assertThat(violation.column())
                                        .as("必须定位到列号")
                                        .isNotNull().isPositive();
                            });
                });
    }

    @Test
    @DisplayName("未知字段的行号精确到该字段所在行")
    void unknownFieldLinePointsAtTheField() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                sysPrompt: hello
                totallyUnknown: 1
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> {
                    SpecViolation violation = ((SpecParseException) thrown).violations().stream()
                            .filter(item -> item.field().equals("totallyUnknown"))
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("未报出未知字段 totallyUnknown"));
                    assertThat(violation.line()).isEqualTo(10);
                    assertThat(violation.column()).isEqualTo(1);
                });
    }

    @Test
    @DisplayName("嵌套结构中的未知字段同样被拒绝并定位")
    void unknownNestedFieldIsRejectedWithPosition() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                    bogus: 1
                model:
                  provider: openai
                  model: gpt-4.1
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> assertThat(((SpecParseException) thrown).violations())
                        .anySatisfy(violation -> {
                            assertThat(violation.field()).isEqualTo("capabilities[0].bogus");
                            assertThat(violation.line()).isEqualTo(10);
                            assertThat(violation.column()).isNotNull().isPositive();
                        }));
    }

    @Test
    @DisplayName("缺少必填字段时报错并指明缺失项")
    void missingRequiredFieldIsRejected() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                model:
                  provider: openai
                  model: gpt-4.1
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> assertThat(((SpecParseException) thrown).violations())
                        .anySatisfy(violation -> {
                            assertThat(violation.field()).isEqualTo("metadata.version");
                            assertThat(violation.message()).contains("metadata.version");
                            assertThat(violation.line()).isNotNull().isPositive();
                        }));
    }

    @Test
    @DisplayName("非法枚举取值被拒绝并给出合法取值集合")
    void illegalEnumValueIsRejectedWithTheAllowedValueSet() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: memory.longterm
                    config:
                      store: NOT_A_VALID_STORE
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> assertThat(((SpecParseException) thrown).violations())
                        .anySatisfy(violation -> {
                            assertThat(violation.field()).isEqualTo("capabilities[0].config.store");
                            assertThat(violation.message())
                                    .contains("NOT_A_VALID_STORE")
                                    .contains("PG_VECTOR")
                                    .contains("IN_MEMORY");
                            assertThat(violation.line()).isNotNull().isPositive();
                        }));
    }

    @Test
    @DisplayName("非 YAML 内容报错且带位置信息")
    void nonYamlContentIsRejectedWithPosition() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                   name: a
                  version: 1.0.0
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> {
                    SpecParseException exception = (SpecParseException) thrown;
                    assertThat(exception.violations()).isNotEmpty();
                    assertThat(exception.violations().get(0).message()).contains("YAML");
                    assertThat(exception.violations().get(0).line())
                            .as("语法错误也必须带行号")
                            .isNotNull().isPositive();
                });
    }

    @Test
    @DisplayName("类型不符的字段被拒绝并带位置")
    void wrongTypedFieldIsRejectedWithPosition() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                  maxIterations: not-a-number
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> assertThat(((SpecParseException) thrown).violations())
                        .anySatisfy(violation -> {
                            assertThat(violation.field()).isEqualTo("model.maxIterations");
                            assertThat(violation.line()).isNotNull().isPositive();
                            assertThat(violation.column()).isNotNull().isPositive();
                        }));
    }

    @Test
    @DisplayName("空内容被拒绝")
    void emptyContentIsRejected() {
        assertThatThrownBy(() -> AgentSpecParser.parse(""))
                .isInstanceOf(SpecParseException.class);
        assertThatThrownBy(() -> AgentSpecParser.parse(null))
                .isInstanceOf(SpecParseException.class);
    }

    @Test
    @DisplayName("parseStrict 返回全部违规项而非抛异常")
    void parseStrictReturnsViolations() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                unknownOne: 1
                unknownTwo: 2
                """;

        List<SpecViolation> violations = AgentSpecParser.parseStrict(yaml);

        assertThat(violations)
                .as("未知字段必须全部报出，而不是只报第一个")
                .extracting(SpecViolation::field)
                .contains("unknownOne", "unknownTwo");
    }

    @Test
    @DisplayName("parseStrict 对合法 YAML 返回空违规列表")
    void parseStrictAcceptsValidYaml() {
        assertThat(AgentSpecParser.parseStrict(VALID_YAML)).isEmpty();
    }

    @Test
    @DisplayName("可选段落缺失时按缺省处理，不拒绝定义")
    void optionalSectionsMayBeOmitted() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: minimal
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                """;

        AgentSpec spec = AgentSpecParser.parse(yaml);

        assertThat(spec.capabilities()).isEmpty();
        assertThat(spec.tools()).isEmpty();
        assertThat(spec.integrations()).isEmpty();
        assertThat(spec.subAgents()).isEmpty();
        assertThat(spec.sessionPolicy()).isNotNull();
        assertThat(spec.workspace()).isNull();
        assertThat(spec.compaction()).isNull();
    }

    @Test
    @DisplayName("失败路径不产出部分结果 —— 抛异常时不返回任何半成品")
    void failedParseProducesNoPartialResult() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                unknown: 1
                """;

        // parse 的返回类型是 AgentSpec —— 失败时抛异常，调用方拿不到任何对象。
        // 这条断言把「失败路径不留残留」钉在签名上：
        // 若实现改成「返回部分结果 + 错误列表」，本方法将无法编译通过。
        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> assertThat(((SpecParseException) thrown).violations())
                        .anySatisfy(violation -> assertThat(violation.field()).isEqualTo("unknown")));
    }

    @Test
    @DisplayName("YAML 与 JSON 两条入口的语义规则一致 —— 同一个非法定义都被拒绝")
    void yamlAndJsonShareTheSameSemanticRules() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: not-semver
                model:
                  provider: openai
                  model: gpt-4.1
                """;
        String json = """
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "a", "version": "not-semver"},
                  "model": {"provider": "openai", "model": "gpt-4.1"}
                }
                """;

        assertThat(AgentSpecParser.parseStrict(yaml))
                .as("YAML 入口必须拒绝非法语义化版本")
                .anySatisfy(violation -> assertThat(violation.field()).isEqualTo("metadata.version"));

        // JSON 入口的语义校验与 YAML 入口调用的是同一个 SpecValidator.validate。
        io.github.itaudio.agentplatform.spec.SpecValidator validator =
                new io.github.itaudio.agentplatform.spec.SpecValidator();
        AgentSpec fromJson = validator.readSpec(json);
        assertThat(validator.validate(fromJson))
                .as("JSON 入口必须以同一套规则拒绝")
                .anySatisfy(violation -> assertThat(violation.field()).isEqualTo("metadata.version"));
    }

    @Test
    @DisplayName("解析器的公开签名不得暴露 YAML 库类型（契约层与序列化库无关）")
    void parserApiMustNotExposeYamlLibraryTypes() {
        for (Method method : AgentSpecParser.class.getDeclaredMethods()) {
            if (Modifier.isPrivate(method.getModifiers())) {
                continue;
            }
            assertNoYamlType(method.getReturnType(), method.getName() + " 的返回类型");
            for (Class<?> parameter : method.getParameterTypes()) {
                assertNoYamlType(parameter, method.getName() + " 的参数类型");
            }
        }
        for (Class<?> field : AgentSpecParser.class.getDeclaredClasses()) {
            assertThat(field.getName())
                    .as("解析器不得暴露 YAML 库的类型")
                    .doesNotContain("yaml.snakeyaml");
        }
    }

    @Test
    @DisplayName("解析结果与 JSON 解析结果结构同构 —— 同一份定义的两种写法产出同一种类型")
    void yamlResultIsStructurallyIdenticalToJsonResult() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                """;

        AgentSpec fromYaml = AgentSpecParser.parse(yaml);
        AgentSpec fromJson = new io.github.itaudio.agentplatform.spec.SpecValidator().readSpec("""
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "a", "version": "1.0.0"},
                  "model": {"provider": "openai", "model": "gpt-4.1"},
                  "capabilities": [{"id": "memory.shortterm", "config": {"maxMessages": 20}}]
                }
                """);

        assertThat(fromYaml.capabilities().get(0)).isEqualTo(fromJson.capabilities().get(0));
        assertThat(fromYaml.metadata()).isEqualTo(fromJson.metadata());
        assertThat(fromYaml.model()).isEqualTo(fromJson.model());
    }

    @Test
    @DisplayName("能力的自由配置项不被 YAML 结构层限制 —— 键集合由能力配置契约裁决")
    void capabilityConfigKeysAreNotRestrictedByTheYamlStructure() {
        // skills 的 enabledSkills 不在 YAML 结构的白名单里 ——
        // 它属于「能力配置」，由 CapabilityConfigSchema 逐能力约束。
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: skills
                    config:
                      enabledSkills:
                        - a
                      requireApproval: true
                      scanEnabled: false
                """;

        AgentSpec spec = AgentSpecParser.parse(yaml);

        assertThat(spec.capabilities().get(0).config())
                .containsEntry("requireApproval", Boolean.TRUE)
                .containsEntry("scanEnabled", Boolean.FALSE);
    }

    @Test
    @DisplayName("自由映射的嵌套结构被完整保留")
    void nestedFreeMappingsArePreserved() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: a
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                capabilities:
                  - id: mcp.client
                    config:
                      perToolPolicy:
                        search: DENY
                        write: ALLOW
                """;

        AgentSpec spec = AgentSpecParser.parse(yaml);

        Map<String, Object> config = spec.capabilities().get(0).config();
        assertThat(config).containsKey("perToolPolicy");
        @SuppressWarnings("unchecked")
        Map<String, Object> perTool = (Map<String, Object>) config.get("perToolPolicy");
        assertThat(perTool).containsEntry("search", "DENY").containsEntry("write", "ALLOW");
    }

    /**
     * 断言给定类型不是 YAML 库的类型。
     *
     * @param type  类型
     * @param where 位置描述
     */
    private static void assertNoYamlType(Class<?> type, String where) {
        assertThat(type.getName())
                .as("%s 不得暴露 YAML 库类型 —— 契约层与序列化库无关", where)
                .doesNotContain("yaml.snakeyaml");
    }
}
