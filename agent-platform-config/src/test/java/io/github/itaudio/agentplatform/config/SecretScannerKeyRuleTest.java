package io.github.itaudio.agentplatform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 凭据扫描器「键名规则」的回归守护 —— Major 6。
 *
 * <p><b>为什么要有这组用例</b>：{@link SecretScanner} 的类文档承诺两条判定规则，
 * 但历史上 {@code scan(String)} 只实现了「已知凭据形态前缀」那一条 ——
 * 「键名命中凭据关键词且取值像凭据」这条规则只以两个独立方法存在，
 * 生产路径上无人调用。
 * 结果是：形如 {@code "password": "hunter2-hunter2"}（无 {@code sk-} 前缀）
 * 的明文<b>扫不出来</b> —— 守护实际比宣称弱一档。
 *
 * <p>本测试把规则 1 钉在 {@code scan()} 这条真实出口上。
 */
class SecretScannerKeyRuleTest {

    @Test
    @DisplayName("Major 6 键名命中凭据关键词且取值像凭据时必须被判为明文")
    void aSecretKeyWithPlaintextValueIsDetected() {
        assertThat(SecretScanner.scan("\"password\": \"hunter2-hunter2\""))
                .as("键名命中 password 且取值像凭据 —— 必须被判定为明文")
                .isNotEmpty();
    }

    @Test
    @DisplayName("Major 6 key=value 形态的明文凭据同样必须被检出")
    void anEqualsStylePlaintextCredentialIsDetected() {
        assertThat(SecretScanner.scan("apiKey=super-secret-value"))
                .as("等号形态的键值对同样必须被判定为明文")
                .isNotEmpty();
    }

    @Test
    @DisplayName("Major 6 引用型键（tokenEnv）承载环境变量名，不得被误报")
    void referenceKeysAreNotFalsePositives() {
        assertThat(SecretScanner.scan("\"tokenEnv\": \"AGENT_PLATFORM_TOKEN\""))
                .as("引用型键承载的是环境变量名，不得误报")
                .isEmpty();
        assertThat(SecretScanner.scan("\"serverId\": \"nexus-internal\""))
                .as("serverId 承载的是标识，不是凭据，不得误报")
                .isEmpty();
    }

    @Test
    @DisplayName("Major 6 凭据关键词键的取值过短时不应误报")
    void shortValuesAreNotFalsePositives() {
        assertThat(SecretScanner.scan("\"password\": \"short\""))
                .as("取值长度不足 8 —— 不构成凭据明文")
                .isEmpty();
    }

    @Test
    @DisplayName("Major 6 非凭据关键词键的长取值不得误报")
    void ordinaryKeysWithLongValuesAreNotFalsePositives() {
        assertThat(SecretScanner.scan("\"description\": \"a-very-long-description-value\""))
                .as("非凭据关键词键不参与规则 1 判定")
                .isEmpty();
    }

    @Test
    @DisplayName("Major 6 嵌套 JSON 中的凭据键同样必须被检出")
    void nestedCredentialKeysAreDetected() {
        String json = """
                {
                  "platform": {
                    "token": "hunter2-hunter2"
                  }
                }
                """;

        assertThat(SecretScanner.scan(json))
                .as("嵌套结构里的凭据键同样必须被判定为明文")
                .isNotEmpty();
    }

    @Test
    @DisplayName("Major 6 扫描结果需指明命中位置，便于定位泄露点")
    void findingsPointAtTheOffendingKey() {
        List<String> findings = SecretScanner.scan("\"password\": \"hunter2-hunter2\"");

        assertThat(findings)
                .as("扫描结果必须能指明是哪个键名命中")
                .anyMatch(finding -> finding.contains("password"));
    }
}
