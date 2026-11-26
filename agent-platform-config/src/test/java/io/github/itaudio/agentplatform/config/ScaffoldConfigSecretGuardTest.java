package io.github.itaudio.agentplatform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 凭据明文守护 —— 「产出文件不含任何密钥明文」这条 SHALL 条款的自动化执行。
 *
 * <p><b>守护的对象</b>：
 * <ul>
 *   <li>配置契约本身<b>不承载</b>任何凭据字段 —— 反射断言无凭据型字段；</li>
 *   <li>配置向导产出的 JSON（示例资源）<b>不含</b>任何明文密钥；</li>
 *   <li>契约只承载<b>引用</b>：环境变量名与 serverId。</li>
 * </ul>
 *
 * <p><b>为什么是自动化守护而不是人眼检查</b>：
 * 「顺手把 token 也填进去」是这类文件最常见的泄露形态，
 * 而人眼在几百行 JSON 里几乎必然漏掉一次。守护测试把这个动作变成一道闸门。
 */
class ScaffoldConfigSecretGuardTest {

    /** Jackson 映射器 —— 只做只读遍历。 */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 读取测试资源中的示例配置。
     *
     * @return 配置 JSON 文本
     * @throws IOException 资源读取失败时抛出
     */
    private static String sampleJson() throws IOException {
        try (var stream = ScaffoldConfigSecretGuardTest.class
                .getResourceAsStream("/sample-config.json")) {
            assertThat(stream).as("示例配置资源必须存在").isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("配置契约不含任何凭据型字段（凭据只以引用形态出现）")
    void theConfigContractHasNoCredentialTypedFields() {
        List<String> forbidden = List.of(
                "token", "password", "secret", "apiKey", "accessKey", "credential", "passwd");

        List<String> offending = new ArrayList<>();
        for (Class<?> type : List.of(
                ScaffoldConfig.class,
                ScaffoldConfig.Organization.class,
                ScaffoldConfig.Coordinates.class,
                ScaffoldConfig.Nexus.class,
                ScaffoldConfig.Platform.class,
                ScaffoldConfig.Observability.class)) {
            for (var method : type.getDeclaredMethods()) {
                if (method.getParameterCount() != 0) {
                    continue;
                }
                String name = method.getName().toLowerCase(java.util.Locale.ROOT);
                // 引用型访问器（tokenEnv / serverId）承载的是**引用**而非凭据本身 —— 豁免。
                if (SecretScanner.isReferenceKey(name)) {
                    continue;
                }
                for (String keyword : forbidden) {
                    if (name.contains(keyword)) {
                        offending.add(type.getSimpleName() + "#" + method.getName());
                    }
                }
            }
        }

        assertThat(offending)
                .as("配置契约不得暴露任何凭据型访问器 —— 凭据只能以环境变量名 / serverId 形态出现")
                .isEmpty();
    }

    @Test
    @DisplayName("配置向导产出的配置文件不含任何明文密钥")
    void theWizardProducedConfigContainsNoPlaintextSecret() throws IOException {
        String json = sampleJson();

        List<String> findings = SecretScanner.scan(json);
        assertThat(findings).as("示例配置中出现了疑似明文密钥").isEmpty();

        // 逐个键值递归核对：凡命中凭据关键词的键，其取值都不得像明文密钥。
        List<String> offending = new ArrayList<>();
        collectPlaintextSecrets(MAPPER.readTree(json), "", offending);

        assertThat(offending)
                .as("配置向导产出的文件里出现了疑似明文密钥")
                .isEmpty();
    }

    @Test
    @DisplayName("凭据相关键只能是引用型（环境变量名 / serverId）")
    void credentialRelatedKeysMustBeReferences() throws IOException {
        JsonNode root = MAPPER.readTree(sampleJson());
        List<String> keys = new ArrayList<>();
        collectKeys(root, "", keys);

        assertThat(keys).isNotEmpty();

        for (String key : keys) {
            String simpleName = key.substring(key.lastIndexOf('.') + 1);
            if (!SecretScanner.isSecretKey(simpleName)) {
                continue;
            }
            assertThat(SecretScanner.isReferenceKey(simpleName))
                    .as("凭据型键 %s 必须是引用型（以 Env / serverId 结尾）", key)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("平台 token 以环境变量名形态承载 —— 引用而非明文")
    void platformTokenIsCarriedAsAnEnvironmentVariableName() throws IOException {
        ScaffoldConfig config = ScaffoldConfigLoader.parse(sampleJson());

        assertThat(config.platform().tokenEnv()).isEqualTo("AGENT_PLATFORM_TOKEN");
        assertThat(SecretScanner.looksLikePlaintextSecret(config.platform().tokenEnv()))
                .as("全大写下划线形态是环境变量名引用，不是明文密钥")
                .isFalse();
    }

    @Test
    @DisplayName("nexus 只承载 serverId 引用，不承载用户名或密码")
    void nexusCarriesOnlyTheServerIdReference() throws IOException {
        ScaffoldConfig config = ScaffoldConfigLoader.parse(sampleJson());

        assertThat(config.nexus().serverId()).isEqualTo("nexus-internal");
        for (var method : ScaffoldConfig.Nexus.class.getDeclaredMethods()) {
            String name = method.getName().toLowerCase(java.util.Locale.ROOT);
            assertThat(name)
                    .as("Nexus 不得暴露用户名 / 密码访问器: %s", method.getName())
                    .doesNotContain("username")
                    .doesNotContain("password")
                    .doesNotContain("credential");
        }
    }

    @Test
    @DisplayName("扫描器能识别真正的明文密钥形态（守护本身有效，不是恒真断言）")
    void theScannerActuallyDetectsPlaintextSecrets() {
        assertThat(SecretScanner.scan("token: sk-abcdef1234567890"))
                .as("已知凭据形态前缀必须被识别")
                .isNotEmpty();
        assertThat(SecretScanner.scan("Authorization: Bearer abcdef123456"))
                .as("Bearer 凭据头必须被识别")
                .isNotEmpty();
        assertThat(SecretScanner.isSecretKey("platformToken")).isTrue();
        assertThat(SecretScanner.isSecretKey("dbPassword")).isTrue();
        assertThat(SecretScanner.isSecretKey("x-api-key")).isTrue();
        assertThat(SecretScanner.isReferenceKey("tokenEnv")).isTrue();
        assertThat(SecretScanner.isReferenceKey("serverId")).isTrue();
        assertThat(SecretScanner.isSecretKey("tokenEnv"))
                .as("引用型键不得被误判为凭据键")
                .isFalse();
        assertThat(SecretScanner.looksLikePlaintextSecret("hunter2-hunter2"))
                .as("小写连字符长串像明文密钥")
                .isTrue();
        assertThat(SecretScanner.looksLikePlaintextSecret("AGENT_PLATFORM_TOKEN"))
                .as("环境变量名形态不像明文密钥")
                .isFalse();
    }

    /**
     * 递归收集 JSON 节点中的所有叶子键路径。
     *
     * @param node 节点
     * @param prefix 路径前缀
     * @param sink 收集器
     */
    private static void collectKeys(JsonNode node, String prefix, List<String> sink) {
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            JsonNode child = entry.getValue();
            if (child.isObject()) {
                collectKeys(child, path, sink);
            } else {
                sink.add(path);
            }
        }
    }

    /**
     * 递归检查 JSON 节点，收集「键命中凭据关键词且取值像明文」的违规。
     *
     * @param node 节点
     * @param prefix 路径前缀
     * @param sink 违规收集器
     */
    private static void collectPlaintextSecrets(JsonNode node, String prefix, List<String> sink) {
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            String path = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
            JsonNode child = entry.getValue();
            if (child.isObject()) {
                collectPlaintextSecrets(child, path, sink);
            } else if (child.isValueNode()) {
                if (SecretScanner.isSecretKey(entry.getKey())
                        && SecretScanner.looksLikePlaintextSecret(child.asText())) {
                    sink.add(path + " = " + child.asText());
                }
            }
        }
    }
}
