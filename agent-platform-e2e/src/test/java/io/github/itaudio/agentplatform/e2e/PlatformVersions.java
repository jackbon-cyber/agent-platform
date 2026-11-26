package io.github.itaudio.agentplatform.e2e;

/**
 * 端到端验证用到的平台版本常量。
 *
 * <p><b>为什么这里写死版本号而不是从 classpath 推导</b>：
 * {@code archetype:generate} 与 {@code mvn agent:deploy} 都以
 * <b>Maven 坐标字符串</b>的形式引用模板与插件，
 * 坐标必须能被 Maven 解析 —— 而 Maven 读的是本地仓库与远端仓库，
 * 不是本测试进程的 classpath。
 * 因此坐标里的版本必须是本仓库当前发布到本地仓库的那个版本。
 *
 * <p><b>它与父 POM 的版本必须一致</b>：
 * 若本仓库版本改了而这里没改，{@code archetype:generate} 会报「模板找不到」——
 * 那是一个明确的失败，不会静默跳过。
 */
final class PlatformVersions {

    /** 平台当前版本 —— 与父 POM 的 {@code <version>} 一致。 */
    static final String CURRENT = "0.1.0-SNAPSHOT";

    /** 端到端验证使用的模型标识 —— 必须已在框架模型注册表注册。 */
    static final String TEST_MODEL = E2eTestModel.MODEL_NAME;

    private PlatformVersions() {
    }
}
