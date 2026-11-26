package io.github.itaudio.agentplatform.archetype;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Archetype 模板资源的结构测试。
 *
 * <p><b>本测试不生成工程</b> —— 生成工程的端到端验证在
 * {@code ArchetypeGeneratedProjectIT} 中（需要真的跑 {@code mvn archetype:generate}）。
 * 本测试负责守住「模板资源本身的内容与结构」——
 * 那些不需要跑 Maven 就能断言的部分。
 *
 * <p><b>为什么两者都要有</b>：
 * 端到端测试慢且需要 Maven 环境，模板内容的小改动（如某个占位符拼错）
 * 用端到端测试排查成本高。本测试能在秒级给出定位。
 */
class ArchetypeTemplateResourcesTest {

    /** 模板资源根目录。 */
    private static final Path TEMPLATE_ROOT = Path.of(
            "src", "main", "resources", "archetype-resources");

    /** 描述符路径。 */
    private static final Path DESCRIPTOR = Path.of(
            "src", "main", "resources", "META-INF", "maven", "archetype-metadata.xml");

    /**
     * 读取模板资源文本。
     *
     * @param relativePath 相对路径
     * @return 文本内容
     * @throws IOException 读取失败时抛出
     */
    private static String readTemplate(String relativePath) throws IOException {
        Path path = TEMPLATE_ROOT.resolve(relativePath);
        assertThat(Files.isRegularFile(path)).as("模板资源必须存在: %s", relativePath).isTrue();
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("模板包含构建描述、定义文件、工具类骨架、应用配置与说明文件五项")
    void theTemplateContainsAllFiveRequiredArtifacts() {
        assertThat(Files.isRegularFile(TEMPLATE_ROOT.resolve("pom.xml"))).isTrue();
        assertThat(Files.isRegularFile(
                TEMPLATE_ROOT.resolve("src/main/resources/agent.yaml"))).isTrue();
        assertThat(Files.isRegularFile(
                TEMPLATE_ROOT.resolve("src/main/java/tools/AgentTools.java"))).isTrue();
        assertThat(Files.isRegularFile(
                TEMPLATE_ROOT.resolve("src/main/resources/application.yml"))).isTrue();
        assertThat(Files.isRegularFile(TEMPLATE_ROOT.resolve("README.md"))).isTrue();
    }

    @Test
    @DisplayName("模板还提供了工具类的单元测试（生成后可直接跑测试）")
    void theTemplateProvidesAToolTest() {
        assertThat(Files.isRegularFile(
                TEMPLATE_ROOT.resolve("src/test/java/tools/AgentToolsTest.java"))).isTrue();
    }

    @Test
    @DisplayName("描述符声明了必需属性与文件集")
    void theDescriptorDeclaresTheRequiredPropertiesAndFileSets() throws IOException {
        String descriptor = Files.readString(DESCRIPTOR, StandardCharsets.UTF_8);

        assertThat(descriptor).contains("<requiredProperty key=\"agentName\">");
        assertThat(descriptor).contains("<requiredProperty key=\"packageName\">");
        assertThat(descriptor).contains("<requiredProperty key=\"agentId\">");
        assertThat(descriptor).contains("<requiredProperty key=\"agentDescription\">");

        assertThat(descriptor).contains("<include>pom.xml</include>");
        assertThat(descriptor).contains("<include>README.md</include>");
        assertThat(descriptor).contains("<include>agent.yaml</include>");
        assertThat(descriptor).contains("<include>application.yml</include>");
        assertThat(descriptor).contains("<include>tools/**/*.java</include>");
    }

    @Test
    @DisplayName("描述符的默认值让「不改任何参数也能生成」成为可能")
    void theDescriptorProvidesUsableDefaults() throws IOException {
        String descriptor = Files.readString(DESCRIPTOR, StandardCharsets.UTF_8);

        assertThat(descriptor).contains("<defaultValue>my-agent</defaultValue>");
        assertThat(descriptor)
                .as("包名默认值必须是合法 Java 包名 —— artifactId 常带连字符，不能直接用")
                .contains("<defaultValue>${groupId}.agent</defaultValue>");
    }

    @Test
    @DisplayName("描述符的包名默认值不含 artifactId（连字符不是合法包名片段）")
    void theDefaultPackageNameDoesNotUseTheArtifactId() throws IOException {
        String descriptor = Files.readString(DESCRIPTOR, StandardCharsets.UTF_8);

        assertThat(descriptor)
                .as("artifactId 常带连字符（如 demo-agent），放进包名会让生成的工程编译失败")
                .doesNotContain("<defaultValue>${groupId}.${artifactId}</defaultValue>");
    }

    @Test
    @DisplayName("定义文件模板预置了能力开关（可仅通过改该文件调整能力）")
    void theDefinitionTemplatePresetsCapabilitySwitches() throws IOException {
        String agentYaml = readTemplate("src/main/resources/agent.yaml");

        assertThat(agentYaml).as("必须预置能力声明").contains("capabilities:");
        assertThat(agentYaml).contains("- id: memory.shortterm");
        assertThat(agentYaml).contains("- id: permission");
        assertThat(agentYaml).contains("- id: tracing");
    }

    @Test
    @DisplayName("定义文件模板预置的能力**全部**是已实现的能力（照抄即可装配）")
    void theDefinitionTemplateOnlyPresetsImplementedCapabilities() throws IOException {
        String agentYaml = readTemplate("src/main/resources/agent.yaml");

        List<String> declared = new ArrayList<>();
        boolean inCapabilities = false;
        for (String rawLine : agentYaml.split("\\R")) {
            String line = rawLine.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (!Character.isWhitespace(rawLine.charAt(0))) {
                inCapabilities = line.startsWith("capabilities:");
                continue;
            }
            if (inCapabilities && line.startsWith("- id:")) {
                declared.add(line.substring("- id:".length()).trim());
            }
        }

        assertThat(declared).isNotEmpty();
        // 契约全表 14 项 —— 由 spec 模块的 CapabilityConfigSchema 定义。
        // 这里断言「格式合法」，实际的「是否在全表内」由 ConfigWizardPageContractTest 断言。
        for (String capabilityId : declared) {
            assertThat(capabilityId)
                    .as("预置的能力标识必须是小写标识符: %s", capabilityId)
                    .matches("[a-z]+(\\.[a-z]+)?");
        }
    }

    @Test
    @DisplayName("定义文件模板不含任何密钥明文（只写环境变量名）")
    void theDefinitionTemplateCarriesNoPlaintextSecret() throws IOException {
        for (String file : List.of(
                "src/main/resources/agent.yaml",
                "src/main/resources/application.yml",
                "README.md")) {
            String content = readTemplate(file);
            assertThat(content)
                    .as("%s 不得出现密钥明文形态", file)
                    .doesNotContain("sk-")
                    .doesNotContain("Bearer ")
                    .doesNotContain("password:")
                    .doesNotContain("AKIA");
        }
    }

    @Test
    @DisplayName("工具类骨架遵守工具方法的调用契约")
    void theToolSkeletonFollowsTheCallingContract() throws IOException {
        String toolSource = readTemplate("src/main/java/tools/AgentTools.java");

        assertThat(toolSource).contains("@AgentTool(");
        assertThat(toolSource).contains("@Parameter(name =");
        assertThat(toolSource).contains("type = ParameterTypes.");
        assertThat(toolSource).contains("public class AgentTools");
        assertThat(toolSource).contains("public String queryOrder(");
    }

    @Test
    @DisplayName("构建描述模板引入平台依赖与打包插件")
    void theBuildDescriptorTemplateWiresThePlatformDependencies() throws IOException {
        String pom = readTemplate("pom.xml");

        assertThat(pom).contains("<artifactId>agent-platform-starter</artifactId>");
        assertThat(pom).contains("<artifactId>agent-platform-spec</artifactId>");
        assertThat(pom).contains("<artifactId>agent-platform-maven-plugin</artifactId>");
        assertThat(pom).contains("<specFile>src/main/resources/agent.yaml</specFile>");
        assertThat(pom).contains("<toolPackage>${packageName}.tools</toolPackage>");
    }

    @Test
    @DisplayName("构建描述模板必须把 agent:package 绑定到 package 阶段")
    void theBuildDescriptorTemplateBindsThePackageGoalToThePackagePhase() throws IOException {
        String pom = readTemplate("pom.xml");

        // <b>为什么必须有这条绑定</b>：goal 声明了 defaultPhase=PACKAGE，
        // 但 Maven <b>不会</b>因为 defaultPhase 就自动执行它 ——
        // 只有被 <executions> 绑定时才进入生命周期。
        // 少了绑定，agent:package 永不执行，制品包（zip 构件）不被 attach，
        // 「以 Maven 坐标引用制品包」这条能力链就断了。
        assertThat(pom)
                .as("模板必须把 agent:package 绑定进生命周期")
                .contains("<executions>")
                .contains("<phase>package</phase>")
                .contains("<goal>package</goal>");
    }

    @Test
    @DisplayName("模板用 archetype 的 ${...} 变量语法（@...@ 是 resources 插件的语法，不适用）")
    void theTemplatesUseArchetypeVariableSyntax() throws IOException {
        for (String file : List.of(
                "pom.xml", "README.md", "src/main/resources/agent.yaml",
                "src/main/resources/application.yml",
                "src/main/java/tools/AgentTools.java",
                "src/test/java/tools/AgentToolsTest.java")) {
            String content = readTemplate(file);
            assertThat(content)
                    .as("%s 必须用 archetype 的 ${...} 变量语法", file)
                    .doesNotContain("@artifactId@")
                    .doesNotContain("@packageName@")
                    .doesNotContain("@agentId@")
                    .doesNotContain("@groupId@")
                    .doesNotContain("@version@");
        }
    }

    @Test
    @DisplayName("构建描述模板用 ${...} 引用 archetype 变量（坐标、包名、描述）")
    void theBuildDescriptorReferencesArchetypeVariables() throws IOException {
        String pom = readTemplate("pom.xml");

        assertThat(pom).contains("<groupId>${groupId}</groupId>");
        assertThat(pom).contains("<artifactId>${artifactId}</artifactId>");
        assertThat(pom).contains("<version>${version}</version>");
        assertThat(pom).contains("<description>${agentDescription}</description>");
    }

    @Test
    @DisplayName("说明文件模板给出可执行命令序列")
    void theReadmeTemplateGivesExecutableCommands() throws IOException {
        String readme = readTemplate("README.md");

        assertThat(readme).contains("mvn clean test");
        assertThat(readme).contains("mvn agent:validate");
        assertThat(readme).contains("mvn agent:package");
    }

    @Test
    @DisplayName("沙箱探测的描述与实现口径一致（判定「真的能用」而非「可执行文件在 PATH 里」）")
    void theSandboxProbeDescriptionMustMatchTheImplementedSemantics() throws IOException {
        String readme = readTemplate("README.md");
        String agentYaml = readTemplate("src/main/resources/agent.yaml");

        for (String template : List.of(readme, agentYaml)) {
            assertThat(template)
                    .as("文档不得声称探测只做可执行文件存在性检查 —— "
                            + "实现判定的是 daemon/集群是否真的可达")
                    .doesNotContain("可执行文件存在性");
            assertThat(template)
                    .as("文档必须说明判定口径是「后端真的能用」")
                    .containsPattern("daemon 可达|集群可达|真的能用");
        }
    }

    @Test
    @DisplayName("沙箱不可用的诊断区分「缺失」与「不可达」两种情形")
    void theSandboxDiagnosticsMustDistinguishMissingFromUnreachable() throws IOException {
        String readme = readTemplate("README.md");

        assertThat(readme)
                .as("两种情形的处置动作完全不同（装 CLI vs 起服务），文档必须区分")
                .contains("未在 PATH 中找到")
                .containsPattern("daemon 不可达|集群不可达");
    }
}
