package io.github.itaudio.agentplatform.spec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 定义版本与身份管理的守护。
 *
 * <p><b>覆盖的验收点</b>：7.6 —— 多版本并存、按名称查询全部版本、
 * 版本号格式非法被拒。
 */
class SpecRegistryTest {

    @Test
    @DisplayName("同一名称的多个版本可分别查询，且内容各自独立")
    void multipleVersionsCoexistWithIndependentContent() {
        SpecRegistry registry = new SpecRegistry();

        registry.register(spec("customer-service", "1.0.0", "第一个版本"));
        registry.register(spec("customer-service", "1.1.0", "第二个版本"));

        assertThat(registry.versionsOf("customer-service"))
                .as("同一名称下的全部版本都要查得到")
                .hasSize(2);
        assertThat(registry.find("customer-service", "1.0.0"))
                .get()
                .extracting(AgentSpec::sysPrompt)
                .isEqualTo("第一个版本");
        assertThat(registry.find("customer-service", "1.1.0"))
                .get()
                .extracting(AgentSpec::sysPrompt)
                .isEqualTo("第二个版本");
        assertThat(registry.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("注册新版本不会覆盖旧版本")
    void registeringANewVersionDoesNotOverwriteTheOldOne() {
        SpecRegistry registry = new SpecRegistry();

        registry.register(spec("a", "1.0.0", "旧"));
        registry.register(spec("a", "1.1.0", "新"));

        assertThat(registry.find("a", "1.0.0"))
                .as("旧版本必须仍可查")
                .get()
                .extracting(AgentSpec::sysPrompt)
                .isEqualTo("旧");
    }

    @Test
    @DisplayName("同名称同版本重复注册时后注册者覆盖先注册者，并返回被覆盖的旧定义")
    void reRegisteringTheSameVersionReplacesIt() {
        SpecRegistry registry = new SpecRegistry();

        assertThat(registry.register(spec("a", "1.0.0", "第一版"))).isEmpty();
        assertThat(registry.register(spec("a", "1.0.0", "第二版")))
                .get()
                .extracting(AgentSpec::sysPrompt)
                .isEqualTo("第一版");
        assertThat(registry.find("a", "1.0.0"))
                .get()
                .extracting(AgentSpec::sysPrompt)
                .isEqualTo("第二版");
    }

    @Test
    @DisplayName("版本号不符合语义化版本格式时被拒绝")
    void illegalVersionIsRejected() {
        SpecRegistry registry = new SpecRegistry();

        assertThatThrownBy(() -> registry.register(spec("a", "1.0", "描述")))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(thrown -> assertThat(thrown.getMessage()).contains("语义化版本"));
        assertThat(registry.size())
                .as("被拒绝的定义不得留下残留")
                .isZero();
    }

    @Test
    @DisplayName("缺少名称或版本的定义被拒绝")
    void definitionsWithoutIdentityAreRejected() {
        SpecRegistry registry = new SpecRegistry();

        assertThatThrownBy(() -> registry.register(spec(null, "1.0.0", "描述")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.register(spec("a", " ", "描述")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.register(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("查询不存在的名称或版本返回空")
    void queryingUnknownDefinitionsReturnsEmpty() {
        SpecRegistry registry = new SpecRegistry();
        registry.register(spec("a", "1.0.0", "描述"));

        assertThat(registry.versionsOf("unknown")).isEmpty();
        assertThat(registry.find("a", "9.9.9")).isEmpty();
        assertThat(registry.find("unknown", "1.0.0")).isEmpty();
        assertThat(registry.find(null, null)).isEmpty();
    }

    @Test
    @DisplayName("名称清单按注册顺序返回")
    void namesAreReturnedInRegistrationOrder() {
        SpecRegistry registry = new SpecRegistry();

        registry.register(spec("beta", "1.0.0", "描述"));
        registry.register(spec("alpha", "1.0.0", "描述"));

        assertThat(registry.names()).containsExactly("beta", "alpha");
    }

    /**
     * 构造一份带指定身份与提示词的定义。
     *
     * @param name       名称
     * @param version    版本
     * @param sysPrompt  提示词
     * @return 智能体定义
     */
    private static AgentSpec spec(String name, String version, String sysPrompt) {
        return new AgentSpec(
                "v1",
                "Agent",
                new Metadata(name, version, "描述", "owner"),
                new ModelSpec("openai", "gpt-4.1", Map.of()),
                sysPrompt,
                List.of(),
                List.of());
    }
}
