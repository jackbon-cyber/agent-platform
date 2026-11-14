package com.company.bj.agent.platform.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.company.bj.agent.platform.config.SecretScanner;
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
 * {@code agent:run} 的守护测试（tasks.md 8.10）。
 *
 * <p><b>本 goal 本期是「登记 ≠ 已实现」的诚实占位</b>（P3 推迟）——
 * 它<b>必须失败</b>，且失败消息要能带开发者找到出路。
 * 这条守护的作用是：防止它将来被改成「静默成功」。
 *
 * <p><b>静默成功为什么比报错更糟</b>：
 * 开发者在 IDE 里敲 {@code mvn agent:run}，看到 BUILD SUCCESS，
 * 以为智能体跑起来了，实际什么也没发生 —— 真正的失败被推迟到下游
 * 发现「没有结果」的时候才暴露，那时定位成本高得多。
 *
 * <p><b>消息要承载的四件事</b>（缺一件，开发者就无从下手）：
 * <ol>
 *   <li><b>状态</b>：尚未实现；</li>
 *   <li><b>不静默成功的说明</b>：本次调用未启动任何智能体、未建立会话；</li>
 *   <li><b>智能体定义文件的实际路径</b>：找到就给出找到的，没找到就给出没找到的 ——
 *       开发者据此知道定义该放在哪；</li>
 *   <li><b>依赖不满足的诊断 + 本期可用的替代路径</b>。</li>
 * </ol>
 *
 * <p><b>反证</b>：断言的不是「抛了异常」，而是<b>消息的具体内容</b>——
 * {@link #thePlaceholderMessageCarriesConcreteContentNotJustAnException}
 * 逐条核对消息里的关键短语。
 * 若将来有人把占位改成静默成功或把消息改成一句无信息的
 * 「not implemented」，这些断言立刻变红。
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
        return mojo;
    }

    /**
     * 取出一段智能体定义文件。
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
    @DisplayName("8.10 agent:run 必然失败（不得静默成功）")
    void theRunGoalAlwaysFails() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .as("本 goal 本期尚未实现 —— 必须失败，绝不能静默成功")
                .isInstanceOf(MojoFailureException.class);
    }

    @Test
    @DisplayName("8.10 失败消息可定位：尚未实现 + 未启动任何智能体 + 未建立会话")
    void theFailureMessageIsLocatable() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("尚未实现")
                .hasMessageContaining("未启动任何智能体")
                .hasMessageContaining("未建立任何会话");
    }

    @Test
    @DisplayName("8.10 失败消息给出智能体定义文件的实际路径（找到时）")
    void theFailureMessagePointsAtTheFoundDefinitionFile(@TempDir Path temp) throws Exception {
        Path spec = writeSpecFile(temp);

        RunMojo mojo = mojoAt(temp.toFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("已找到智能体定义")
                .hasMessageContaining(spec.toAbsolutePath().normalize().toString());
    }

    @Test
    @DisplayName("8.10 失败消息给出未找到的定义文件路径（找不到时）")
    void theFailureMessagePointsAtTheMissingDefinitionFile(@TempDir Path temp) throws Exception {
        RunMojo mojo = mojoAt(temp.toFile());
        Path expected = temp.resolve(SPEC_FILE).normalize();

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("未找到智能体定义")
                .hasMessageContaining(expected.toString());
    }

    @Test
    @DisplayName("8.10 失败消息含依赖诊断与本期可用的替代路径")
    void theFailureMessageCarriesDiagnosticsAndAlternativePath() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("依赖不满足时的诊断信息")
                .hasMessageContaining("agent-platform-runtime")
                .hasMessageContaining("运行时装配入口")
                .hasMessageContaining("本期可用的替代路径")
                .hasMessageContaining("agent-platform-core")
                .hasMessageContaining("装配门面");
    }

    @Test
    @DisplayName("8.10 失败消息不含任何凭据")
    void theFailureMessageCarriesNoCredential() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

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
    @DisplayName("反证：占位消息承载的是具体内容，而不是一句「抛了异常」")
    void thePlaceholderMessageCarriesConcreteContentNotJustAnException() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .satisfies(thrown -> {
                    String message = ((MojoFailureException) thrown).getMessage();
                    // <b>为什么逐条核对短语</b>：只断言「抛了 MojoFailureException」
                    // 是一条<b>恒真断言</b> —— 换成一句「not implemented」也照样通过。
                    // 守护必须钉住「消息里有哪几句话」，否则占位退化时无人察觉。
                    assertThat(message)
                            .as("消息必须说明本 goal 本期尚未实现")
                            .contains("agent:run")
                            .contains("尚未实现");
                    assertThat(message)
                            .as("消息必须声明本次调用没有真的跑起来")
                            .contains("本次调用未启动任何智能体")
                            .contains("未建立任何会话");
                    assertThat(message)
                            .as("消息必须指出智能体定义文件在哪")
                            .contains("智能体定义");
                    assertThat(message)
                            .as("消息必须给出依赖诊断与替代路径")
                            .contains("依赖不满足时的诊断信息")
                            .contains("本期可用的替代路径");
                });
    }

    @Test
    @DisplayName("反证：占位失败是 goal 自身的失败，不是被其它异常掩盖")
    void thePlaceholderFailsOnItsOwnTermsNotByIncidentalException() throws Exception {
        RunMojo mojo = mojoAt(new File(".").getAbsoluteFile());

        assertThatThrownBy(mojo::execute)
                .as("必须是 goal 主动抛出的失败，而非路径解析等偶然异常")
                .isExactlyInstanceOf(MojoFailureException.class)
                .hasMessageContaining("agent:run");
    }
}
