package io.github.itaudio.agentplatform.core.capability;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 完整示例文档的「可装配性」守护。
 *
 * <p><b>为什么需要这道守护</b>：
 * 示例文档的头注释与 spec README 都承诺「照抄本文件即可得到一份
 * <b>可装配</b>的智能体定义」。但 tasks.md 7.7 的字面要求只是
 * 「示例能被<b>校验器</b>接受且示例中的每个配置键在代码中存在」——
 * 这两条都成立时，示例仍可能声明了<b>尚未实现</b>的能力，
 * 于是照抄者一装配就撞上「能力未注册」异常。
 *
 * <p><b>这就是「文档承诺 &gt; 实现兑现」的典型形态</b>：
 * 校验通过给人「示例是对的」的错觉，而真正用起来才发现它跑不起来。
 *
 * <p><b>本守护把承诺钉成断言</b>：示例声明的每个能力标识，
 * 都必须已有能力实现（{@link ImplementedCapabilities}）。
 * 将来若有新能力落地并希望进入示例，可直接加进来；
 * 而若有人误把未实现的能力写进示例，本守护立即失败。
 *
 * <p><b>为什么只做单向断言</b>（示例 ⊆ 已实现，而不是反过来）：
 * 反向断言（已实现 ⊆ 示例）不成立 —— 例如 {@code mcp.server} 有能力类，
 * 但它是「服务端端点尚未实现」的占位，故意不出现在示例里。
 * 反向断言会把这类<b>有意保留</b>的占位误判为「悬空实现」，
 * 反而逼迫示例声明本不该声明的能力。
 */
class AgentSpecExampleAssemblabilityTest {

    /** 示例文档在 classpath 上的位置。 */
    private static final String EXAMPLE_RESOURCE = "/examples/customer-service-agent.yaml";

    @Test
    @DisplayName("示例文档声明的每个能力都已实现 —— 照抄即可装配")
    void everyCapabilityDeclaredByTheExampleIsAlreadyImplemented() {
        AgentSpec spec = AgentSpecParser.parse(readExample());

        Set<String> declared = spec.capabilities().stream()
                .map(capability -> capability.id())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());

        Set<String> implemented = ImplementedCapabilities.byCapabilityId().keySet();

        assertThat(declared)
                .as("示例文档只能声明已实现的能力 —— 未实现的能力声明会在装配期报「能力未注册」")
                .isNotEmpty()
                .allSatisfy(capabilityId -> assertThat(implemented)
                        .as("示例声明了尚无实现的能力 %s（已实现: %s）", capabilityId, implemented)
                        .contains(capabilityId));
    }

    /**
     * 读取示例文档。
     *
     * @return 示例文档文本
     */
    private static String readExample() {
        try (InputStream in = AgentSpecExampleAssemblabilityTest.class.getResourceAsStream(EXAMPLE_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("示例文档不在 classpath 上: " + EXAMPLE_RESOURCE);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("读取示例文档失败: " + EXAMPLE_RESOURCE, e);
        }
    }
}
