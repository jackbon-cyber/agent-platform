package io.github.itaudio.agentplatform.e2e;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 生成工程夹具 —— §10.1 与 §10.2 共用。
 *
 * <p><b>它做什么</b>：真的用 {@code archetype:generate} 生成一个工程，
 * 然后把「七类能力的定义」与「业务工具类」写进去 ——
 * 之后由各测试自己跑 {@code agent:validate} / {@code agent:package} / {@code agent:deploy}。
 *
 * <p><b>为什么用 Archetype 而不是手写 pom</b>：
 * §10.1 的验收句是「经 Archetype 生成工程」——
 * 断言的是<b>模板本身可用</b>，而不是「测试作者手写了一个类似的 pom」。
 * 手写 pom 只能证明「手写的 pom 能构建」，证明不了「Archetype 生成的工程能构建」。
 *
 * <p><b>为什么不用固定版本的模板坐标</b>：模板坐标里的版本必须与
 * 本仓库当前版本一致，否则 {@code archetype:generate} 会在本地仓库里找不到模板。
 */
final class GeneratedProjectFixture {

    /** 模板坐标的组织标识。 */
    private static final String ARCHETYPE_GROUP_ID = "io.github.itaudio.agentplatform";

    /** 模板坐标的构件标识。 */
    private static final String ARCHETYPE_ARTIFACT_ID = "agent-platform-archetype";

    /** 生成工程的目录名。 */
    static final String PROJECT_DIRECTORY = "demo-agent";

    /** 生成工程的包名根。 */
    static final String PACKAGE_ROOT = "io.github.itaudio.agentplatform.it";

    /** 智能体标识。 */
    static final String AGENT_ID = "demo-agent";

    /** 智能体版本。 */
    static final String AGENT_VERSION = "1.0.0";

    /**
     * 七类能力的定义 —— 记忆、知识检索、沙箱、技能、MCP、追踪、权限。
     *
     * <p>这份清单就是 §10.1 的验收对象：
     * 「一个声明了记忆、知识检索、沙箱、技能、MCP、追踪、权限七类能力的智能体」。
     */
    static final List<String> SEVEN_CAPABILITY_IDS = List.of(
            "memory.shortterm",
            "rag.generic",
            "sandbox",
            "skills",
            "mcp.client",
            "tracing",
            "permission");

    private GeneratedProjectFixture() {
    }

    /**
     * 生成工程。
     *
     * @param generationDirectory 生成目录
     * @return 生成出的工程目录
     * @throws IOException 读写失败时抛出
     * @throws InterruptedException 等待被中断时抛出
     */
    static Path generate(Path generationDirectory) throws IOException, InterruptedException {
        Files.createDirectories(generationDirectory);
        MavenRunner.runSuccessfully(generationDirectory, List.of(
                "archetype:generate",
                "-DarchetypeGroupId=" + ARCHETYPE_GROUP_ID,
                "-DarchetypeArtifactId=" + ARCHETYPE_ARTIFACT_ID,
                "-DarchetypeVersion=" + PlatformVersions.CURRENT,
                "-DgroupId=" + PACKAGE_ROOT,
                "-DartifactId=" + PROJECT_DIRECTORY,
                "-Dversion=" + AGENT_VERSION + "-SNAPSHOT",
                "-DpackageName=" + PACKAGE_ROOT,
                "-DagentName=" + AGENT_ID,
                "-DagentId=" + AGENT_ID,
                "-DagentDescription=端到端验证用的演示智能体",
                "-DdefaultModel=" + PlatformVersions.TEST_MODEL));
        return generationDirectory.resolve(PROJECT_DIRECTORY);
    }

    /**
     * 写入七类能力的定义文件 —— 覆盖 Archetype 模板里的默认定义。
     *
     * <p><b>为什么覆盖而不是直接用模板里的</b>：
     * 模板里的默认定义已经含七类能力，但它们是<b>模板占位</b>；
     * §10.1 要求「编写定义与工具」这一环节也是链路的一部分 ——
     * 这里显式重写定义，使断言落在「本测试写入的这份定义」上。
     *
     * @param project 工程目录
     * @throws IOException 写文件失败时抛出
     */
    static void writeSevenCapabilityDefinition(Path project) throws IOException {
        Files.writeString(
                project.resolve("src/main/resources/agent.yaml"),
                sevenCapabilityDefinitionYaml(),
                StandardCharsets.UTF_8);
    }

    /**
     * 返回七类能力的定义原文。
     *
     * @return YAML 原文
     */
    static String sevenCapabilityDefinitionYaml() {
        return """
                apiVersion: v1
                kind: Agent
                metadata:
                  name: %s
                  version: %s
                  description: 端到端验证用的演示智能体
                  owner: platform-team
                model:
                  provider: openai
                  model: %s
                  parameters:
                    temperature: 0.2
                    maxTokens: 4096
                  fallbackModel: %s
                  maxIterations: 10
                  executionTimeout: 60000
                sysPrompt: 你是端到端验证用的演示智能体。
                capabilities:
                  - id: memory.shortterm
                    config:
                      maxMessages: 20
                      maxTokens: 4096
                  - id: rag.generic
                    config:
                      topK: 5
                      injectLimit: 3
                      knowledgeIds:
                        - default-knowledge
                      provider: local-lexical
                  - id: sandbox
                    config:
                      timeoutSeconds: 60
                      idleTimeoutSeconds: 300
                      cpuLimit: 1.0
                      memoryLimitMb: 512
                      ephemeralStorageMb: 1024
                      isolation: CONTAINER
                      imageWhitelist:
                        - python:3.12
                      leaseWaitPolicy: WAIT
                      leaseWaitSeconds: 30
                  - id: skills
                    config:
                      maxSkills: 32
                      enabledSkills: []
                      disabledSkills: []
                      requireApproval: false
                      scanEnabled: true
                      unusedThresholdDays: 90
                  - id: mcp.client
                    config:
                      timeoutMillis: 20000
                      initializationTimeoutMillis: 5000
                      transport: SSE
                      namespace: default
                      servers: []
                      disabledTools: []
                      defaultPolicy: REQUIRE_APPROVAL
                      perToolPolicy: {}
                      rateLimit: 20
                      rateLimitWindowSeconds: 60
                      onServerFailure: CONTINUE
                  - id: tracing
                    config:
                      enabled: 1.0
                      exporter: OTLP
                  - id: permission
                    config:
                      defaultPolicy: REQUIRE_APPROVAL
                      perTool:
                        query-order: ALLOW
                      knownTools:
                        - query-order
                tools:
                  - id: query-order
                    permissionPolicy: ALLOW
                    config:
                      topK: 5
                sessionPolicy:
                  timeout: 300000
                  maxTurns: 20
                  historyWindow: 10
                  persistent: false
                """.formatted(AGENT_ID, AGENT_VERSION, PlatformVersions.TEST_MODEL,
                PlatformVersions.TEST_MODEL);
    }

    /**
     * 写入业务工具类 —— 与定义里的工具声明一一对应。
     *
     * <p><b>为什么工具类必须与定义对得上</b>：
     * {@code agent:validate} 会校验「工具声明」与「工具类上的
     * {@code @AgentTool} 注解」是否一致 —— 两边对不上时校验失败。
     * 这正是「编写定义与工具」这一步的真实约束。
     *
     * @param project 工程目录
     * @throws IOException 写文件失败时抛出
     */
    static void writeToolClass(Path project) throws IOException {
        Path toolFile = project.resolve("src/main/java")
                .resolve(PACKAGE_ROOT.replace('.', '/'))
                .resolve("tools")
                .resolve("AgentTools.java");
        Files.createDirectories(toolFile.getParent());
        Files.writeString(toolFile, toolClassSource(), StandardCharsets.UTF_8);
    }

    /**
     * 返回业务工具类的源码。
     *
     * <p><b>为什么签名与 Archetype 模板里的骨架一致</b>：
     * 模板自带一份 {@code AgentToolsTest}，它按
     * {@code queryOrder(String, boolean)} 调用工具类。
     * 本方法<b>覆盖</b>模板的工具类（模板里的那份是占位），
     * 若覆盖后的签名与模板测试对不上，生成工程就<b>编译不过</b> ——
     * 那会掩盖「链路能不能跑通」这个真正要验的东西。
     * 因此这里保持签名与参数名一致，只替换实现内容。
     *
     * @return Java 源码
     */
    static String toolClassSource() {
        return """
                package %s.tools;

                import io.github.itaudio.agentplatform.plugin.tool.AgentTool;
                import io.github.itaudio.agentplatform.plugin.tool.Parameter;
                import io.github.itaudio.agentplatform.plugin.tool.ParameterTypes;

                public class AgentTools {

                    @AgentTool(description = "按订单标识查询订单")
                    public String queryOrder(
                            @Parameter(name = "orderId", type = ParameterTypes.STRING,
                                    description = "订单标识") String orderId,
                            @Parameter(name = "verbose", type = ParameterTypes.BOOLEAN,
                                    description = "是否返回详情字段", required = false) boolean verbose) {
                        if (orderId == null || orderId.isBlank()) {
                            throw new IllegalArgumentException("订单标识不能为空");
                        }
                        return verbose
                                ? "order:" + orderId + ":status=PAID"
                                : "order:" + orderId;
                    }
                }
                """.formatted(PACKAGE_ROOT);
    }

    /**
     * 写入脚手架配置契约 —— {@code agent:deploy} 靠它找到制品仓库与平台地址。
     *
     * @param project 工程目录
     * @param repositoryUrl 制品仓库地址（本地目录形态）
     * @param platformBaseUrl 平台地址
     * @throws IOException 写文件失败时抛出
     */
    static void writeScaffoldConfig(
            Path project, String repositoryUrl, String platformBaseUrl) throws IOException {
        Files.writeString(
                project.resolve("agent-platform-config.json"),
                """
                        {
                          "organization": {
                            "name": "端到端验证组织",
                            "shortName": "e2e",
                            "domain": "io.github.itaudio",
                            "product": "agent"
                          },
                          "coordinates": {
                            "groupId": "%s",
                            "artifactIdPrefix": "%s",
                            "version": "%s-SNAPSHOT",
                            "packageRoot": "%s"
                          },
                          "nexus": {
                            "enabled": true,
                            "url": "%s",
                            "snapshotUrl": "%s",
                            "serverId": "e2e-local"
                          },
                          "platform": {
                            "baseUrl": "%s",
                            "defaultModel": "%s",
                            "defaultTenant": "default",
                            "tokenEnv": "AGENT_PLATFORM_E2E_TOKEN"
                          },
                          "observability": {
                            "otlpEndpoint": "http://localhost:4318",
                            "serviceName": "agent-platform-e2e",
                            "sampleRatio": 1.0
                          },
                          "capabilities": [
                            "memory.shortterm",
                            "rag.generic",
                            "sandbox",
                            "skills",
                            "mcp.client",
                            "tracing",
                            "permission"
                          ]
                        }
                        """.formatted(
                                PACKAGE_ROOT,
                                PROJECT_DIRECTORY,
                                AGENT_VERSION,
                                PACKAGE_ROOT,
                                jsonString(repositoryUrl),
                                jsonString(repositoryUrl),
                                jsonString(platformBaseUrl),
                                PlatformVersions.TEST_MODEL),
                StandardCharsets.UTF_8);
    }

    /**
     * 把文本转成 JSON 字符串内容（<b>不含</b>外层引号）。
     *
     * <p><b>为什么必须转义</b>：制品仓库地址在 Windows 上是
     * {@code D:\...\repository} 形态 —— 反斜杠是 JSON 的转义引导符，
     * 不转义就会把路径里的 {@code \r}、{@code \t} 等当成转义序列，
     * 报「Unrecognized character escape」。
     *
     * <p><b>为什么不含引号</b>：调用处的模板已经写好了引号
     * （{@code "url": "%s"}），本方法只负责内容本身的转义 ——
     * 再加引号就会变成 {@code ""D:\...""}，JSON 解析器会报
     * 「was expecting comma to separate Object entries」。
     *
     * @param value 原始文本
     * @return JSON 字符串内容
     */
    private static String jsonString(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
