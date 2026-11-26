package io.github.itaudio.agentplatform.spec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.spec.port.PortSelection;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import io.github.itaudio.agentplatform.spec.yaml.SpecParseException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 集成声明的端口选择段的语义守护。
 *
 * <p><b>本类守护「新增的可选段落不破坏既有定义」这一事实</b>：
 * <ol>
 *   <li>不含 {@code ports} 段的既有 YAML 必须照常解析，且 {@code ports()} 为空列表；</li>
 *   <li>含 {@code ports} 段的 YAML 与 JSON 必须把端口选择正确读出；</li>
 *   <li>{@code ports} 段里的未知子字段必须被拒绝，且违规项带<b>字段名与行号</b>。</li>
 * </ol>
 *
 * <p><b>为什么第 3 条重要</b>：YAML 形状层对未声明字段一律拒绝。
 * 若 {@code ports} 段没被登记进形状结构，写了 {@code ports} 的 YAML
 * 会被当成「未知字段」拒掉 —— 新字段不可用。
 * 反之，若形状层把它登记成「自由结构」，段里的拼写错误就会静默通过 ——
 * 两种错误都必须在形状层被拦住。
 */
class IntegrationSpecPortsTest {

    /** 端口标识 —— 消息总线层。 */
    private static final String MESSAGE_BUS = "message.bus";

    /** 实现标识。 */
    private static final String IMPLEMENTATION = "rocketmq-impl";

    /** 不含端口选择段的既有 YAML。 */
    private static final String YAML_WITHOUT_PORTS = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: customer-service
              version: 1.0.0
            model:
              provider: openai
              model: gpt-4.1
            integrations:
              - id: mcp-primary
                type: mcp
                endpoint: https://mcp.example.com
                enabled: true
                config:
                  transport: SSE
            """;

    /** 含端口选择段的 YAML。 */
    private static final String YAML_WITH_PORTS = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: customer-service
              version: 1.0.0
            model:
              provider: openai
              model: gpt-4.1
            integrations:
              - id: mcp-primary
                type: mcp
                endpoint: https://mcp.example.com
                enabled: true
                config:
                  transport: SSE
                ports:
                  - portId: message.bus
                    implementationId: rocketmq-impl
                    options:
                      queue: orders
                      retries: 3
            """;

    /** 端口选择段里写了未知子字段的 YAML。 */
    private static final String YAML_WITH_UNKNOWN_PORT_FIELD = """
            apiVersion: v1
            kind: Agent
            metadata:
              name: customer-service
              version: 1.0.0
            model:
              provider: openai
              model: gpt-4.1
            integrations:
              - id: mcp-primary
                type: mcp
                ports:
                  - portId: message.bus
                    implementationId: rocketmq-impl
                    unknownField: oops
            """;

    @Test
    @DisplayName("不含端口选择段的既有 YAML 照常解析，端口选择段为空列表")
    void legacyYamlWithoutPortsStillParsesWithEmptyPorts() {
        AgentSpec spec = AgentSpecParser.parse(YAML_WITHOUT_PORTS);

        assertThat(spec.integrations()).hasSize(1);
        assertThat(spec.integrations().get(0).ports())
                .as("既有定义无需修改即可通过 —— 端口选择段缺省必须为空列表而不是报错")
                .isEmpty();
    }

    @Test
    @DisplayName("含端口选择段的 YAML 把端口选择正确读出")
    void yamlWithPortsIsParsed() {
        AgentSpec spec = AgentSpecParser.parse(YAML_WITH_PORTS);

        assertThat(spec.integrations().get(0).ports()).hasSize(1);
        PortSelection selection = spec.integrations().get(0).ports().get(0);
        assertThat(selection.portId()).isEqualTo(MESSAGE_BUS);
        assertThat(selection.implementationId()).isEqualTo(IMPLEMENTATION);
        assertThat(selection.options())
                .as("差异化选项必须原样读出 —— 实现方的差异化配置靠它传递")
                .containsEntry("queue", "orders")
                .containsEntry("retries", 3);
    }

    @Test
    @DisplayName("含端口选择段的 JSON 经反序列化同样读出")
    void jsonWithPortsIsDeserialized() throws Exception {
        String json = """
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "customer-service", "version": "1.0.0"},
                  "model": {"provider": "openai", "model": "gpt-4.1"},
                  "integrations": [
                    {
                      "id": "mcp-primary",
                      "type": "mcp",
                      "endpoint": "https://mcp.example.com",
                      "enabled": true,
                      "ports": [
                        {
                          "portId": "message.bus",
                          "implementationId": "rocketmq-impl",
                          "options": {"queue": "orders"}
                        }
                      ]
                    }
                  ]
                }
                """;

        AgentSpec spec = new SpecValidator().readSpec(json);

        assertThat(spec.integrations().get(0).ports()).hasSize(1);
        assertThat(spec.integrations().get(0).ports().get(0).portId()).isEqualTo(MESSAGE_BUS);
        assertThat(spec.integrations().get(0).ports().get(0).implementationId())
                .isEqualTo(IMPLEMENTATION);
    }

    @Test
    @DisplayName("旧 JSON（不含端口选择段）仍能反序列化")
    void legacyJsonWithoutPortsStillDeserializes() throws Exception {
        String json = """
                {
                  "apiVersion": "v1",
                  "kind": "Agent",
                  "metadata": {"name": "customer-service", "version": "1.0.0"},
                  "model": {"provider": "openai", "model": "gpt-4.1"},
                  "integrations": [
                    {
                      "id": "mcp-primary",
                      "type": "mcp",
                      "endpoint": "https://mcp.example.com",
                      "enabled": true
                    }
                  ]
                }
                """;

        AgentSpec spec = new SpecValidator().readSpec(json);

        assertThat(spec.integrations().get(0).ports())
                .as("旧 JSON 必须照常反序列化 —— 定义格式是已发布的契约")
                .isEmpty();
    }

    @Test
    @DisplayName("端口选择段里的未知子字段被拒绝，违规项含字段名与行号")
    void unknownFieldInsidePortSelectionIsRejectedWithLocation() {
        assertThatThrownBy(() -> AgentSpecParser.parse(YAML_WITH_UNKNOWN_PORT_FIELD))
                .as("未知子字段必须被拒绝 —— 否则拼写错误会静默通过")
                .isInstanceOf(SpecParseException.class)
                .satisfies(thrown -> {
                    List<SpecViolation> violations = ((SpecParseException) thrown).violations();
                    assertThat(violations)
                            .as("违规项必须指出字段名")
                            .anyMatch(violation -> violation.message().contains("unknownField"));
                    assertThat(violations)
                            .as("违规项必须带行号 —— 运维要靠它定位到源文件")
                            .anyMatch(violation -> violation.line() != null && violation.line() > 0);
                });
    }

    @Test
    @DisplayName("端口选择段缺少必填的端口标识时被拒")
    void portSelectionWithoutPortIdIsRejected() {
        String yaml = """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: customer-service
                  version: 1.0.0
                model:
                  provider: openai
                  model: gpt-4.1
                integrations:
                  - id: mcp-primary
                    type: mcp
                    ports:
                      - implementationId: rocketmq-impl
                """;

        assertThatThrownBy(() -> AgentSpecParser.parse(yaml))
                .as("端口标识是必填项 —— 缺失必须被拒")
                .isInstanceOf(SpecParseException.class);
    }

    @Test
    @DisplayName("旧的五分量构造仍然可用 —— 新增分量不得破坏既有调用点")
    void legacyFiveComponentConstructorStillCompiles() {
        IntegrationSpec integration = new IntegrationSpec(
                "mcp-primary", "mcp", "https://mcp.example.com", Boolean.TRUE, java.util.Map.of());

        assertThat(integration.ports())
                .as("旧构造点产出的集成声明必须带空的端口选择段")
                .isEmpty();
    }

    @Test
    @DisplayName("集成声明的规范化保留端口选择段")
    void normalizedKeepsPortSelections() {
        IntegrationSpec integration = new IntegrationSpec(
                "mcp-primary",
                "mcp",
                "https://mcp.example.com",
                Boolean.TRUE,
                java.util.Map.of(),
                List.of(new PortSelection(MESSAGE_BUS, IMPLEMENTATION, java.util.Map.of())));

        assertThat(integration.normalized().ports())
                .as("规范化不得丢掉端口选择段 —— 那会让装配期拿不到实现选择")
                .hasSize(1);
        assertThatCode(() -> new SpecValidator().validate(
                new AgentSpec(
                        "v1",
                        "Agent",
                        new Metadata("customer-service", "1.0.0", null, null),
                        new ModelSpec("openai", "gpt-4.1", java.util.Map.of()),
                        null,
                        List.of(),
                        List.of(),
                        List.of(integration),
                        List.of(),
                        SessionPolicy.defaults())))
                .as("端口选择段不得引入新的语义违规")
                .doesNotThrowAnyException();
    }
}
