package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 脚手架工程的本地运行验证 —— 「开箱即用」的守护。
 *
 * <p><b>它守护什么</b>：用脚手架模板生成的工程，
 * 执行 {@code mvn agent:run} 时<b>不得</b>因为「能力未注册」而失败。
 *
 * <p><b>为什么这条守护不可省</b>：
 * 脚手架模板预置了 8 项能力，而生产装配一度从未注册任何能力 ——
 * 于是「{@code mvn agent:run}」在生成工程上<b>必然</b>报
 * {@code CapabilityNotRegisteredException}。
 * 而当时的端到端用例会<b>手工接线</b>能力（测试辅助类），
 * 把这个缺陷完全遮住了 ——
 * 「测试全绿」与「生成工程根本跑不起来」可以同时成立。
 *
 * <p><b>本守护盯住失败点的位置</b>，而不是「跑成功」：
 * {@code agent:run} 需要真实模型可达（API Key 与网络），
 * 端到端环境二者皆无，因此它<b>必然</b>在调用期之前失败。
 * 本用例断言的是<b>失败推进到了模型解析那一步</b>，
 * 而不是停在「能力未注册」那一步 ——
 * 后者才是缺陷本身。
 *
 * <p><b>为什么不用「跑成功」做断言</b>：
 * 那要求端到端环境有真实模型凭据，会让本用例变成
 * 「凭据是否配置的检测」而不是「能力装配是否就绪的检测」。
 */
class ScaffoldLocalRunTest {

    /** 「能力未注册」的错误标识 —— 缺陷的直接特征。 */
    private static final String CAPABILITY_NOT_REGISTERED = "能力未注册";

    /** 装配期失败的分段标识。 */
    private static final String ASSEMBLY_FAILURE = "运行失败于装配阶段";

    @Test
    @DisplayName("脚手架生成的工程本地运行时不再因能力未注册而失败")
    void theGeneratedProjectRunsPastCapabilityRegistration(@TempDir Path temp) throws Exception {
        // ① 真生成脚手架工程 —— 用的是发布到本地仓库的模板。
        Path project = GeneratedProjectFixture.generate(temp.resolve("generated"));

        // ② 真跑 agent:run。
        //    模型不可达是预期内的 —— 本用例断言的是「失败点不在能力注册那一步」。
        MavenRunner.Result run =
                MavenRunner.run(project, List.of("agent:run", "-Dagent.input=你好"), java.util.Map.of());

        assertThat(run.exitCode())
                .as("没有模型凭据时本次运行必然失败 —— 断言的是失败原因，不是成功:\n%s", run.output())
                .isNotZero();

        assertThat(run.output())
                .as("生成工程不得再因「能力未注册」而失败 —— 那正是本变更要修的缺陷")
                .doesNotContain(CAPABILITY_NOT_REGISTERED);

        assertThat(run.output())
                .as("失败必须推进到装配期的模型解析那一步，而不是停在能力注册那一步")
                .contains(ASSEMBLY_FAILURE);
    }
}
