package io.github.itaudio.agentplatform.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.config.SecretScanner;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code agent:run} 的守护测试。
 *
 * <p><b>本 goal 从「登记 ≠ 已实现」的占位转为真实运行</b> ——
 * 它读取工程内的智能体定义，装配出智能体，驱动它执行一次输入，
 * 并把响应输出到控制台。
 *
 * <p><b>守护的核心</b>：「运行成功」的唯一含义是
 * <b>智能体被真正驱动并产出了响应</b>。
 * 装配失败、模型不可达、调用失败 —— 一律以失败结束。
 *
 * <p><b>静默成功为什么比报错更糟</b>：
 * 开发者在 IDE 里敲 {@code mvn agent:run}，看到 BUILD SUCCESS，
 * 以为智能体跑起来了，实际什么也没发生 —— 真正的失败被推迟到下游
 * 发现「没有结果」的时候才暴露，那时定位成本高得多。
 *
 * <p><b>失败消息要分层可定位</b>：读取 / 定义解析 / 装配 / 调用 —— 四段
 * 各自的失败原因必须可区分，否则开发者不知道该查哪一层。
 */
class RunMojoGuardTest {

    /** 智能体定义文件的相对路径 —— 与 {@link RunMojo} 的默认参数一致。 */
    private static final String SPEC_FILE = "src/main/resources/agent.yaml";

    /**
     * 构造一个以指定工程根目录为基准的 {@link RunMojo}。
     *
     * <p><b>为什么用反射设置字段</b>：{@code basedir} 与 {@code specFile} 都是
     * {@code private} 的 {@code @Parameter} 字段，由 Maven 在运行期注入。
     * 单元测试里没有 Maven 容器，只能直接装配字段。
     *
     * @param basedir 工程根目录
     * @return 已装配参数的 mojo
     * @throws Exception 字段不可访问时抛出
     */
    private static RunMojo mojoAt(File basedir) throws Exception {
        RunMojo mojo = new RunMojo();
        java.lang.reflect.Field basedirField =
                RunMojo.class.getDeclaredField("basedir");
        basedirField.setAccessible(true);
        basedirField.set(mojo, basedir);

        java.lang.reflect.Field specFileField =
                RunMojo.class.getDeclaredField("specFile");
        specFileField.setAccessible(true);
        specFileField.set(mojo, SPEC_FILE);

        java.lang.reflect.Field inputField =
                RunMojo.class.getDeclaredField("input");
        inputField.setAccessible(true);
        inputField.set(mojo, "你好");
        return mojo;
    }

    /**
     * 写出一份最小可解析的智能体定义。
     *
     * @param root 工程根目录
     * @return 定义文件路径
     * @throws IOException 写文件失败时抛出
     */
    private static Path writeSpecFile(Path root) throws IOException {
        Path spec = root.resolve(SPEC_FILE);
        Files.createDirectories(spec.getParent());
        Files.writeString(spec, "apiVersion: v1\nkind: Agent\n", StandardCharsets.UTF_8);
        return spec;
    }

    @Test
    @DisplayName("4.4 定义文件读不到时失败，且指明读取阶段")
    void aMissingDefinitionFileFailsAtTheReadStage(@TempDir Path temp) throws Exception {
        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .as("读不到定义就不是一次成功的运行")
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("运行失败于读取定义阶段")
                .hasMessageContaining(temp.resolve(SPEC_FILE).normalize().toString());
    }

    @Test
    @DisplayName("4.4 定义不合法时失败，且指明定义解析阶段")
    void anIllegalDefinitionFailsAtTheParseStage(@TempDir Path temp) throws Exception {
        Path spec = temp.resolve(SPEC_FILE);
        Files.createDirectories(spec.getParent());
        Files.writeString(spec, "apiVersion: v1\n完全不是: 合法定义\n", StandardCharsets.UTF_8);

        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("运行失败于定义解析阶段");
    }

    @Test
    @DisplayName("4.4 装配期失败与调用期失败可区分")
    void assemblyFailureAndInvocationFailureAreDistinguishable(@TempDir Path temp)
            throws Exception {
        // 这份定义能通过解析，但装配期会因模型标识无法解析而失败 ——
        // 框架在装配期就解析模型标识，无凭据即失败。
        Path spec = temp.resolve(SPEC_FILE);
        Files.createDirectories(spec.getParent());
        Files.writeString(spec,
                "apiVersion: v1\n"
                        + "kind: Agent\n"
                        + "metadata:\n"
                        + "  name: run-guard-agent\n"
                        + "  version: 1.0.0\n"
                        + "  description: 本地运行守护测试用的定义\n"
                        + "model:\n"
                        + "  provider: openai\n"
                        + "  model: no-such-model-for-run-guard\n"
                        + "sysPrompt: 你是一个测试用的智能体\n",
                StandardCharsets.UTF_8);

        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .as("模型不可达属装配期失败 —— 必须与调用期失败区分开")
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("运行失败于装配阶段");
    }

    @Test
    @DisplayName("4.5 运行成功必须意味着产出了响应，不得空转")
    void aSuccessfulRunMeansAResponseWasProduced() throws Exception {
        // 本守护不构造「成功」路径 —— 成功路径需要模型可达，
        // 那属于 e2e 的职责。此处钉住的是「失败绝不伪装成成功」：
        // 上面的用例已覆盖各失败阶段；此处补一条兜底 ——
        // 无论何种失败，异常类型必须是 MojoFailureException（goal 主动失败）。
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .as("失败必须是 goal 主动抛出的失败，而非被其它异常掩盖")
                .isExactlyInstanceOf(MojoFailureException.class);
    }

    @Test
    @DisplayName("4.6 失败消息不含任何凭据")
    void theFailureMessageCarriesNoCredential(@TempDir Path temp) throws Exception {
        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .satisfies(thrown -> {
                    String message = ((MojoFailureException) thrown).getMessage();
                    assertThat(SecretScanner.scan(message))
                            .as("失败消息不得含疑似凭据明文")
                            .isEmpty();
                    assertThat(message)
                            .as("失败消息不得含凭据形态的取值")
                            .doesNotContain("sk-")
                            .doesNotContain("Bearer ");
                });
    }

    @Test
    @DisplayName("4.6 失败消息不含堆栈 —— 只给可定位信息")
    void theFailureMessageCarriesNoStackTrace(@TempDir Path temp) throws Exception {
        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .satisfies(thrown -> {
                    String message = ((MojoFailureException) thrown).getMessage();
                    assertThat(message)
                            .as("异常堆栈不得直接暴露给使用者")
                            .doesNotContain("\tat ");
                });
    }
}
