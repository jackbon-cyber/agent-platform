package io.github.itaudio.agentplatform.spec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 完整示例文档的守护（tasks.md 7.7）。
 *
 * <p><b>为什么需要守护</b>：示例文档一旦与实现漂移，
 * 读者照着示例写出来的定义就<b>跑不起来</b> —— 而示例是文档里唯一的「可执行说明」。
 * 因此这里守护两件事：
 *
 * <ol>
 *   <li>示例能被<b>校验器</b>接受（不是只被解析器接受 —— 校验器才有能力标识、
 *       枚举值域、权限策略这些语义规则）；</li>
 *   <li>示例里的<b>每一个能力配置键</b>在 {@code CapabilityConfigSchema} 里
 *       都<b>真实存在</b> —— 不存在「文档里有、代码里没有」的键。</li>
 * </ol>
 */
class AgentSpecExampleDocumentTest {

    /** 示例文档在 classpath 上的位置。 */
    private static final String EXAMPLE_RESOURCE = "/examples/customer-service-agent.yaml";

    @Test
    @DisplayName("示例文档能被校验器接受 —— 文档即一份可用的定义")
    void theExampleDocumentIsAcceptedByTheValidator() {
        AgentSpec spec = AgentSpecParser.parse(readExample());
        assertThatCode(() -> new SpecValidator().validate(spec))
                .as("示例文档必须通过完整语义校验（能力标识、枚举值域、权限策略）")
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("示例文档覆盖 §7.7 要求的全部段落")
    void theExampleDocumentCoversEveryRequiredSection() {
        AgentSpec spec = AgentSpecParser.parse(readExample());

        assertThat(spec.capabilities())
                .as("示例必须含能力开关")
                .isNotEmpty();
        assertThat(spec.tools())
                .as("示例必须含工具策略")
                .isNotEmpty();
        assertThat(spec.integrations())
                .as("示例必须含 MCP / 外部集成声明")
                .isNotEmpty();
        assertThat(spec.subAgents())
                .as("示例必须含子智能体声明")
                .isNotEmpty();
        assertThat(spec.sessionPolicy())
                .as("示例必须含会话策略")
                .isNotNull();
        assertThat(spec.workspace())
                .as("示例必须含工作区模式")
                .isNotNull();
        assertThat(spec.compaction())
                .as("示例必须含上下文压缩策略")
                .isNotNull();
    }

    @Test
    @DisplayName("示例里出现的每一个能力标识都在契约全表内")
    void everyCapabilityIdInTheExampleIsInTheContractTable() {
        AgentSpec spec = AgentSpecParser.parse(readExample());

        List<String> unknown = spec.capabilities().stream()
                .map(CapabilitySpec::id)
                .filter(id -> !CapabilityConfigSchema.isKnownCapability(id))
                .toList();

        assertThat(unknown)
                .as("示例里的能力标识必须全部在契约全表内（14 项）")
                .isEmpty();
    }

    @Test
    @DisplayName("示例里的每一个能力配置键在代码中都真实存在")
    void everyCapabilityConfigKeyInTheExampleExistsInCode() {
        AgentSpec spec = AgentSpecParser.parse(readExample());

        List<String> missing = new ArrayList<>();
        for (CapabilitySpec capability : spec.capabilities()) {
            Set<String> known = knownConfigKeys(capability.id());
            if (known == null) {
                // 契约全表外的标识由上一条测试拦截；这里不重复报错。
                continue;
            }
            for (String key : capability.config().keySet()) {
                if (!known.contains(key)) {
                    missing.add(capability.id() + "." + key);
                }
            }
        }

        assertThat(missing)
                .as("示例里的每一个配置键都必须在 CapabilityConfigSchema 里真实登记 —— "
                        + "不存在「文档里有、代码里没有」的键")
                .isEmpty();
    }

    @Test
    @DisplayName("示例里的每一个工具策略取值都在权限策略枚举内")
    void everyToolPermissionPolicyInTheExampleIsAKnownEnumValue() {
        AgentSpec spec = AgentSpecParser.parse(readExample());

        Set<String> allowed = Set.of("ALLOW", "DENY", "REQUIRE_APPROVAL");
        List<String> unknown = spec.tools().stream()
                .map(ToolSpec::permissionPolicy)
                .filter(policy -> policy != null && !allowed.contains(policy))
                .toList();

        assertThat(unknown)
                .as("示例里的工具权限策略取值必须在契约枚举内")
                .isEmpty();
    }

    @Test
    @DisplayName("示例文档本身可被严格解析 —— 未知字段会立刻暴露漂移")
    void theExampleDocumentParsesStrictly() {
        assertThatCode(() -> AgentSpecParser.parseStrict(readExample()))
                .as("示例文档必须通过严格解析（含未知字段检查）")
                .doesNotThrowAnyException();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 读取示例文档的原文。
     *
     * @return YAML 原文
     */
    private static String readExample() {
        try (InputStream in = AgentSpecExampleDocumentTest.class.getResourceAsStream(EXAMPLE_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("示例文档不在 classpath 上: " + EXAMPLE_RESOURCE);
            }
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            try {
                AgentSpecParser.parse(text);
            } catch (RuntimeException e) {
                System.out.println("EXAMPLEDIG message=" + e.getMessage());
                if (e instanceof io.github.itaudio.agentplatform.spec.yaml.SpecParseException pe) {
                    pe.violations().forEach(v -> System.out.println("EXAMPLEDIG V field=" + v.field()
                            + " | msg=" + v.message() + " | line=" + v.line() + " col=" + v.column()));
                }
                throw e;
            }
            return text;
        } catch (IOException e) {
            throw new UncheckedIOException("读取示例文档失败: " + EXAMPLE_RESOURCE, e);
        }
    }

    /**
     * 返回指定能力在契约里登记的全部配置键。
     *
     * @param capabilityId 能力标识
     * @return 配置键集合；能力不在契约全表内时返回 {@code null}
     */
    private static Set<String> knownConfigKeys(String capabilityId) {
        List<CapabilityConfigSchema.ConfigKey> keys =
                CapabilityConfigSchema.allowedKeys(capabilityId);
        if (keys == null || keys.isEmpty()) {
            return null;
        }
        return keys.stream()
                .map(CapabilityConfigSchema.ConfigKey::key)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /**
     * 防止 IDE 误删未使用的导入。
     *
     * @return 空映射
     */
    static Map<String, Object> unusedGuard() {
        return Map.of();
    }
}
