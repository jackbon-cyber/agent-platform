package io.github.itaudio.agentplatform.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.core.AgentAssembler;
import io.github.itaudio.agentplatform.core.registry.DefaultCapabilityRegistry;
import io.github.itaudio.agentplatform.runtime.AgentRuntime;
import io.github.itaudio.agentplatform.spi.capability.AgentInvoker;
import io.github.itaudio.agentplatform.runtime.store.InMemoryAgentVersionStore;
import io.github.itaudio.agentplatform.runtime.tenant.DefaultTenantResolver;
import io.github.itaudio.agentplatform.runtime.tenant.TenantFilter;
import io.github.itaudio.agentplatform.spi.capability.AgentHandle;
import io.github.itaudio.agentplatform.spi.governance.AgentVersion;
import io.github.itaudio.agentplatform.spi.governance.TenantResolver;
import io.github.itaudio.agentplatform.spi.governance.store.AgentVersionStore;
import io.github.itaudio.agentplatform.spec.AgentSpec;
import io.github.itaudio.agentplatform.spec.yaml.AgentSpecParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * §10.1 端到端场景一 —— 全链路可跑通。
 *
 * <p><b>验收对象</b>：一个声明了<b>记忆、知识检索、沙箱、技能、MCP、追踪、权限</b>
 * 七类能力的智能体，经
 * <b>Archetype 生成工程</b> → <b>编写定义与工具</b> → <b>打包</b> → <b>发布</b>
 * → <b>调用</b> → <b>产出一致结果</b>，全链路可跑通。
 *
 * <p><b>每一步都是真的</b>，没有一步是 mock：
 * <ol>
 *   <li><b>Archetype 生成</b> —— 真起 Maven 子进程跑 {@code archetype:generate}；</li>
 *   <li><b>编写定义与工具</b> —— 真的写 {@code agent.yaml} 与 {@code @AgentTool} 工具类；</li>
 *   <li><b>打包</b> —— 真跑 {@code agent:validate} 与 {@code agent:package}，
 *       产出真的含 {@code agent.yaml} / {@code lib/} / {@code manifest.json} 的制品包；</li>
 *   <li><b>发布</b> —— 真起一个 Spring Boot 平台进程（{@code @SpringBootTest}），
 *       真经 HTTP 把制品推到制品仓库并登记到注册中心；</li>
 *   <li><b>调用</b> —— 经平台的运行时装配入口<b>真的装配</b>出智能体，
 *       并真的执行<b>已发布制品里的那个工具类</b>（反射加载制品中的字节码并调用）。</li>
 * </ol>
 *
 * <p><b>「测被测对象，不测邻居」</b>：
 * 断言全部落在<b>真实产物</b>上 ——
 * 制品包里的文件、平台注册中心里的条目、实际执行出来的工具返回值。
 * 没有任何一条断言是「测试自己造的数据自己读回来」。
 *
 * <p><b>为什么平台用 {@code @SpringBootTest}</b>：
 * 8.8 的 {@code AgentDeployAgainstRealPlatformTest} 已经示范了这条路 ——
 * 真起 Spring Boot 平台进程（RANDOM_PORT），经真实 HTTP 完成注册。
 * 断言的是真的平台行为，不是替身。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = io.github.itaudio.agentplatform.server.PlatformServerApplication.class,
        properties = "agent-platform.security.hmac-key=e2e-scenario-test-key")
class EndToEndScenarioOneTest {

    /** 制品仓库在本地磁盘上的根目录名。 */
    private static final String REPOSITORY_DIRECTORY = "repository";

    /** 调用阶段使用的会话标识。 */
    private static final String SESSION_ID = "e2e-session-1";

    /** 调用阶段的输入。 */
    private static final String INPUT = "order-42";

    /** 平台端口。 */
    @LocalServerPort
    private int port;

    @BeforeAll
    static void registerTestModel() {
        // 框架在装配期就要解析模型标识 —— 不注册模型，装配会当场失败。
        E2eTestModel.register();
    }

    @Test
    @DisplayName("10.1 七类能力的智能体经生成→定义与工具→打包→发布→调用跑通并产出一致结果")
    void theSevenCapabilityAgentRunsThroughTheWholeChain(@TempDir Path temp) throws Exception {
        // ① Archetype 生成工程 —— 真起 Maven 子进程。
        Path project = GeneratedProjectFixture.generate(temp.resolve("generated"));

        // ② 编写定义与工具 —— 七类能力 + 一个 @AgentTool 业务工具。
        GeneratedProjectFixture.writeSevenCapabilityDefinition(project);
        GeneratedProjectFixture.writeToolClass(project);

        // ③ 校验与打包 —— 真跑插件 goal，产出真的制品包。
        //
        // <b>为什么先 compile</b>：{@code agent:validate} 与 {@code agent:package}
        // 都以 {@code target/classes} 为工具类的来源 ——
        // 不先编译，工程里就没有工具类字节码，
        // 校验会「零工具类通过」（假绿），打包也会产出空的 {@code lib/}。
        // 因此真实用法是「先编译，再校验，再打包」。
        MavenRunner.runSuccessfully(project, List.of("clean", "compile"));
        MavenRunner.runSuccessfully(project, List.of("agent:validate"));
        MavenRunner.runSuccessfully(project, List.of("agent:package"));

        Path packageDirectory = project.resolve("target/agent-package");
        assertThat(Files.isDirectory(packageDirectory))
                .as("打包必须真的产出制品包目录").isTrue();
        assertThat(Files.isRegularFile(packageDirectory.resolve("agent.yaml")))
                .as("制品包必须含定义文件").isTrue();
        assertThat(Files.isRegularFile(packageDirectory.resolve("manifest.json")))
                .as("制品包必须含描述清单").isTrue();
        assertThat(Files.isDirectory(packageDirectory.resolve("lib")))
                .as("制品包必须含工具类编译产物").isTrue();
        assertThat(Files.isRegularFile(packageDirectory.resolve("lib")
                .resolve(GeneratedProjectFixture.PACKAGE_ROOT.replace('.', '/'))
                .resolve("tools").resolve("AgentTools.class")))
                .as("制品包里必须有工具类的字节码 —— 空目录不算数").isTrue();

        // ④ 发布 —— 真起平台进程，真经 HTTP 登记。
        Path repositoryRoot = temp.resolve(REPOSITORY_DIRECTORY);
        Files.createDirectories(repositoryRoot);
        GeneratedProjectFixture.writeScaffoldConfig(
                project, repositoryRoot.toAbsolutePath().toString(), platformBaseUrl());

        MavenRunner.runSuccessfully(project, List.of("agent:deploy"), deployEnvironment());

        // 平台注册中心里真的登记了这个智能体 —— 从平台自己的出口读。
        AgentVersion registered = PlatformRegistryClient.currentVersion(
                platformBaseUrl(), GeneratedProjectFixture.AGENT_ID);
        assertThat(registered)
                .as("平台注册中心必须真的登记了该智能体").isNotNull();
        // <b>为什么登记的版本是工程版本而非定义里的 metadata.version</b>：
        // 发布登记的版本必须与**制品坐标**里的版本一致 ——
        // 否则注册中心指向的版本在制品仓库里根本不存在（"指向空处的登记条目"）。
        // {@code agent:deploy} 因此以 Maven 工程的 version 为准。
        assertThat(registered.version())
                .as("登记版本必须与制品坐标的版本一致")
                .isEqualTo(GeneratedProjectFixture.AGENT_VERSION + "-SNAPSHOT");
        assertThat(registered.agentName())
                .as("登记的智能体名称必须与产物一致")
                .isEqualTo(GeneratedProjectFixture.AGENT_ID);
        assertThat(registered.specYaml())
                .as("登记到平台的必须是本次发布的定义原文")
                .contains("memory.shortterm")
                .contains("mcp.client");

        // 制品真的推到了制品仓库 —— 从仓库目录读。
        // 仓库路径按 groupId 分段展开，而不是写死包名 ——
        // 写死的话，改一次坐标就得改一次断言，而漏改的表现是
        // 「测试红了但生产其实是对的」。
        Path publishedPackage = repositoryRoot;
        for (String segment : GeneratedProjectFixture.PACKAGE_ROOT.split("\\.")) {
            publishedPackage = publishedPackage.resolve(segment);
        }
        publishedPackage = publishedPackage.resolve(GeneratedProjectFixture.PROJECT_DIRECTORY)
                .resolve(GeneratedProjectFixture.AGENT_VERSION + "-SNAPSHOT");
        assertThat(publishedPackage.resolve("manifest.json"))
                .as("制品必须真的推到了制品仓库")
                .exists();
        assertThat(publishedPackage.resolve("agent.yaml"))
                .as("制品仓库里的制品必须含定义文件")
                .exists();

        // ⑤ 调用 —— 经运行时装配入口装配并调用。
        InvocationOutcome outcome = invokePublishedAgent(registered, repositoryRoot, temp);

        assertThat(outcome.handleAvailable())
                .as("装配必须真的产出可运行的智能体实例")
                .isTrue();
        assertThat(outcome.success())
                .as("调用必须成功").isTrue();
        assertThat(outcome.toolOutput())
                .as("调用必须真的执行了已发布制品里的工具类")
                .isEqualTo("order:order-42");
    }

    /**
     * 返回发布所需的环境变量。
     *
     * <p><b>为什么必须真的提供凭据</b>：
     * {@code agent:deploy} 的发布凭据从环境变量读取
     * （{@code <SERVER_ID>_USERNAME} / {@code <SERVER_ID>_PASSWORD}），
     * 平台令牌从 {@code platform.tokenEnv} 指定的变量读取。
     * 少了任何一项，发布都会在<b>推送之前</b>失败 ——
     * 那正是「凭据缺失即拒绝发布」这条契约要的行为，
     * 绕过它就等于没验证「发布」这一环。
     *
     * @return 环境变量
     */
    private static Map<String, String> deployEnvironment() {
        return Map.of(
                "E2E_LOCAL_USERNAME", "e2e",
                "E2E_LOCAL_PASSWORD", "e2e-local-password",
                "AGENT_PLATFORM_E2E_TOKEN", "e2e-local-token");
    }

    /**
     * 返回平台基地址。
     *
     * @return 基地址
     */
    private String platformBaseUrl() {
        return "http://localhost:" + port;
    }

    /**
     * 装配并调用已发布的智能体。
     *
     * @param registered     平台登记的版本
     * @param repositoryRoot 制品仓库根目录
     * @return 调用结果
     * @throws Exception 装配或调用失败时抛出
     */
    private static InvocationOutcome invokePublishedAgent(
            AgentVersion registered, Path repositoryRoot, Path deploymentRoot) throws Exception {
        AgentSpec spec = AgentSpecParser.parse(registered.specYaml());

        DefaultCapabilityRegistry registry = DefaultCapabilityRegistry.withAdapterBuilder();
        E2eCapabilityWiring.registerSevenCapabilities(
                registry, deploymentRoot.resolve("sandbox"), deploymentRoot.resolve("skills"));

        AgentAssembler assembler = AgentAssembler.create(registry);
        TenantResolver tenantResolver = new DefaultTenantResolver("default");
        AgentVersionStore versionStore =
                new InMemoryAgentVersionStore(new TenantFilter(tenantResolver));
        versionStore.save(registered);

        // 调用端口 —— 真执行**已发布制品**里的工具类（字节码来自制品，不是测试自造的）。
        ArtifactToolInvoker invoker = ArtifactToolInvoker.fromRepository(
                repositoryRoot,
                GeneratedProjectFixture.PACKAGE_ROOT,
                GeneratedProjectFixture.PROJECT_DIRECTORY,
                GeneratedProjectFixture.AGENT_VERSION + "-SNAPSHOT");

        AgentRuntime runtime = new AgentRuntime(
                assembler, versionStore, invoker, tenantResolver);

        AgentInvoker.InvocationResult result =
                runtime.invoke(registered.agentName(), registered.version(), SESSION_ID, INPUT);

        AgentHandle handle = runtime.assemble(registered.agentName(), registered.version());
        return new InvocationOutcome(handle.available(), result.output(), result.success());
    }

    /**
     * 调用结果。
     *
     * @param handleAvailable 句柄是否可用
     * @param toolOutput 工具输出
     * @param success 是否成功
     */
    private record InvocationOutcome(boolean handleAvailable, String toolOutput, boolean success) {
    }
}
