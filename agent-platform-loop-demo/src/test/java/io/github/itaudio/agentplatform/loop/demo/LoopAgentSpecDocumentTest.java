package io.github.itaudio.agentplatform.loop.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import io.github.itaudio.agentplatform.spec.CapabilitySpec;
import io.github.itaudio.agentplatform.spec.SpecValidator;
import io.github.itaudio.agentplatform.spec.ToolSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 四条 Loop 智能体定义的守护。
 *
 * <p><b>为什么这些定义必须走真实的解析器与校验器</b>：
 * 定义文件是「照抄即可用」的文档 ——
 * 若它与代码里的契约漂移（能力标识拼错、配置键不存在、权限策略取值非法），
 * 读者照抄后会在装配期遇到难以定位的报错。
 * 因此这里用<b>真实的</b>解析器与校验器跑一遍，并逐字比对配置键。
 *
 * <p><b>为什么权限收紧要被断言</b>：
 * 四条线的权限边界是闭环的<b>物理保证</b> ——
 * 修复线才有写权限，复验线没有，资产线不碰代码。
 * 若某条线的权限被放宽，「谁都能改代码」就会变成事实，
 * 而证据链的独立性随之瓦解。
 * 这些断言必须存在，否则边界只存在于提示词里。
 */
class LoopAgentSpecDocumentTest {

    /** 四条 Loop 的定义文件。 */
    private static final List<String> LOOP_SPECS = List.of(
            "/loop/find-loop.yaml",
            "/loop/fix-loop.yaml",
            "/loop/verify-loop.yaml",
            "/loop/asset-loop.yaml");

    /** 合法权限策略取值集合。 */
    private static final Set<String> PERMISSION_POLICIES =
            Set.of("ALLOW", "DENY", "REQUIRE_APPROVAL");

    @Test
    @DisplayName("四条 Loop 定义都能被校验器接受")
    void everyLoopSpecPassesTheValidator() {
        for (String resource : LOOP_SPECS) {
            AgentSpec spec = parse(resource);

            assertThatCode(() -> new SpecValidator().validate(spec))
                    .as("定义必须通过完整语义校验（能力标识、枚举值域、权限策略）: %s", resource)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("四条 Loop 定义都能被严格解析 —— 未知字段立刻暴露漂移")
    void everyLoopSpecParsesStrictly() {
        for (String resource : LOOP_SPECS) {
            assertThatCode(() -> AgentSpecParser.parseStrict(read(resource)))
                    .as("定义必须通过严格解析（含未知字段检查）: %s", resource)
                    .doesNotThrowAnyException();
        }
    }

    @Test
    @DisplayName("四条 Loop 定义里的每一个能力配置键在契约中都真实存在")
    void everyCapabilityConfigKeyExistsInContract() {
        List<String> missing = new ArrayList<>();
        for (String resource : LOOP_SPECS) {
            for (CapabilitySpec capability : parse(resource).capabilities()) {
                Set<String> known = knownConfigKeys(capability.id());
                if (known == null) {
                    continue;
                }
                for (String key : capability.config().keySet()) {
                    if (!known.contains(key)) {
                        missing.add(resource + " → " + capability.id() + "." + key);
                    }
                }
            }
        }

        assertThat(missing)
                .as("定义里的每一个配置键都必须在 CapabilityConfigSchema 里真实登记 —— "
                        + "不存在「文档里有、代码里没有」的键")
                .isEmpty();
    }

    @Test
    @DisplayName("四条 Loop 定义里的权限策略取值都在枚举内")
    void everyPermissionPolicyIsAKnownEnumValue() {
        List<String> unknown = new ArrayList<>();
        for (String resource : LOOP_SPECS) {
            for (ToolSpec tool : parse(resource).tools()) {
                String policy = tool.permissionPolicy();
                if (policy != null && !PERMISSION_POLICIES.contains(policy)) {
                    unknown.add(resource + " → " + tool.id() + " = " + policy);
                }
            }
        }

        assertThat(unknown).isEmpty();
    }

    @Test
    @DisplayName("发现线是只读的 —— 不得有写代码或合并的权限")
    void findLoopIsReadOnly() {
        Map<String, String> policies = perToolPolicies("/loop/find-loop.yaml");

        assertThat(policies)
                .as("发现线的边界是「只发现并记录」—— 写权限会让证据链被污染")
                .containsEntry("code.write", "DENY")
                .containsEntry("git.commit", "DENY")
                .containsEntry("git.merge", "DENY");
        assertThat(policies.get("test.run")).isEqualTo("ALLOW");
    }

    @Test
    @DisplayName("修复线可写代码但不得合并 —— 合并是人工闸门")
    void fixLoopCanWriteButNotMerge() {
        Map<String, String> policies = perToolPolicies("/loop/fix-loop.yaml");

        assertThat(policies)
                .as("修复线是唯一有写权限的线")
                .containsEntry("code.write", "ALLOW")
                .containsEntry("git.commit", "ALLOW")
                .containsEntry("git.merge-request.open", "ALLOW");
        assertThat(policies)
                .as("合并必须由人工把关 —— 端口契约里根本没有 merge 方法，这里再挡一层")
                .containsEntry("git.merge", "DENY");
    }

    @Test
    @DisplayName("复验线是独立的 —— 没有写代码的权限")
    void verifyLoopCannotWriteCode() {
        Map<String, String> policies = perToolPolicies("/loop/verify-loop.yaml");

        assertThat(policies)
                .as("复验的独立性由工具权限保证，而不是靠提示词里那句「你不要改代码」")
                .containsEntry("code.write", "DENY")
                .containsEntry("git.commit", "DENY")
                .containsEntry("git.merge", "DENY");
        assertThat(policies.get("loop.state.write")).isEqualTo("ALLOW");
    }

    @Test
    @DisplayName("资产线不碰代码 —— 晋升必须过人工审批")
    void assetLoopCannotTouchCodeAndRequiresApproval() {
        Map<String, String> policies = perToolPolicies("/loop/asset-loop.yaml");

        assertThat(policies)
                .as("资产线的产出是测试资产，不是修复")
                .containsEntry("code.write", "DENY")
                .containsEntry("test.run", "DENY");
        assertThat(policies)
                .as("晋升必须过人工审批这一道闸")
                .containsEntry("loop.asset.promote", "REQUIRE_APPROVAL");
    }

    @Test
    @DisplayName("四条 Loop 定义里的工具权限策略与逐工具策略一致")
    void toolPolicyAndPerToolPolicyDoNotConflict() {
        List<String> conflicts = new ArrayList<>();
        for (String resource : LOOP_SPECS) {
            AgentSpec spec = parse(resource);
            Map<String, String> perTool = perToolPolicies(spec);
            for (ToolSpec tool : spec.tools()) {
                String declared = perTool.get(tool.id());
                if (declared == null) {
                    conflicts.add(resource + " → " + tool.id() + " 未登记在 perTool 中");
                    continue;
                }
                if (!declared.equals(tool.permissionPolicy())) {
                    conflicts.add(resource + " → " + tool.id()
                            + " 工具声明为 " + tool.permissionPolicy()
                            + " 但逐工具策略为 " + declared);
                }
            }
        }

        assertThat(conflicts)
                .as("工具声明与逐工具策略不一致时，装配期会以哪个为准是不确定的 —— 必须一致")
                .isEmpty();
    }

    @Test
    @DisplayName("四条 Loop 定义里的工具都已登记为已知工具")
    void everyToolIsRegisteredAsKnown() {
        List<String> unknown = new ArrayList<>();
        for (String resource : LOOP_SPECS) {
            AgentSpec spec = parse(resource);
            Set<String> knownTools = knownToolsOf(spec);
            for (ToolSpec tool : spec.tools()) {
                if (!knownTools.contains(tool.id())) {
                    unknown.add(resource + " → " + tool.id());
                }
            }
        }

        assertThat(unknown)
                .as("逐工具策略引用的工具必须是已声明的工具 —— 否则策略永远不会被检查")
                .isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 取指定定义的逐工具策略。
     *
     * @param resource 定义资源路径
     * @return 工具标识 → 策略
     */
    private static Map<String, String> perToolPolicies(String resource) {
        return perToolPolicies(parse(resource));
    }

    /**
     * 取指定定义的逐工具策略。
     *
     * @param spec 智能体定义
     * @return 工具标识 → 策略
     */
    private static Map<String, String> perToolPolicies(AgentSpec spec) {
        Map<String, String> policies = new LinkedHashMap<>();
        for (CapabilitySpec capability : spec.capabilities()) {
            if (!"permission".equals(capability.id())) {
                continue;
            }
            Object perTool = capability.config().get("perTool");
            if (!(perTool instanceof Map<?, ?> map)) {
                continue;
            }
            map.forEach((key, value) -> policies.put(String.valueOf(key), String.valueOf(value)));
        }
        return policies;
    }

    /**
     * 取指定定义的已知工具清单。
     *
     * @param spec 智能体定义
     * @return 工具标识集合
     */
    private static Set<String> knownToolsOf(AgentSpec spec) {
        Set<String> known = new java.util.LinkedHashSet<>();
        for (CapabilitySpec capability : spec.capabilities()) {
            if (!"permission".equals(capability.id())) {
                continue;
            }
            Object list = capability.config().get("knownTools");
            if (list instanceof List<?> items) {
                items.forEach(item -> known.add(String.valueOf(item)));
            }
        }
        return known;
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
     * 解析指定资源上的定义。
     *
     * @param resource 资源路径
     * @return 智能体定义
     */
    private static AgentSpec parse(String resource) {
        return AgentSpecParser.parse(read(resource));
    }

    /**
     * 读取指定资源的原文。
     *
     * @param resource 资源路径
     * @return YAML 原文
     */
    private static String read(String resource) {
        try (InputStream in = LoopAgentSpecDocumentTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("定义文件不在 classpath 上: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("读取定义文件失败: " + resource, e);
        }
    }
}
