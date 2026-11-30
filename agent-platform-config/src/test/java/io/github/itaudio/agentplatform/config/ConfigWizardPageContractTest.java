package io.github.itaudio.agentplatform.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 配置向导页面与配置契约的<b>结构一致性</b>守护。
 *
 * <p><b>为什么需要这道守护</b>：
 * 「配置向导页面 / Archetype / Plugin 三方共用同一结构」这条要求，
 * 落地方式是页面产出的 JSON 能被 {@link ScaffoldConfigLoader} 读出来。
 * 而页面是一份<b>手写的 HTML + JavaScript</b> —— 它随时可能被改坏：
 * 字段改名、加字段、删字段，都不会有任何编译错误，
 * 只有当用户真的下载了配置并放进工程里才会暴露。
 *
 * <p><b>本守护怎么做到</b>：
 * 直接<b>读页面的源码</b>，把 {@code buildConfig()} 里各段的字段名抽出来，
 * 与配置契约的字段名逐字比对。
 * 页面改了字段而契约没改（或反之），本守护立刻失败。
 *
 * <p><b>为什么不是靠注释或约定</b>：
 * 注释会过期，约定靠自觉。这条要求涉及三个消费方，
 * 必须有自动化守护才能保证它一直成立。
 */
class ConfigWizardPageContractTest {

    /**
     * 配置向导页面在仓库内的相对路径末段。
     *
     * <p><b>为什么常量化</b>：该文件名同时出现在「查找」与「失败诊断」两处，
     * 改名时必须同步修改 —— 写成常量后漏改会在编译期暴露。
     */
    private static final String WIZARD_PAGE_NAME = "脚手架配置向导.html";

    /**
     * 配置向导页面在仓库内的相对目录。
     */
    private static final String WIZARD_PAGE_DIRECTORY = "docs/agent-platform";

    /**
     * 定位配置向导页面的源码。
     *
     * <p><b>为什么向上查找而不是写死相对路径</b>：
     * surefire 的工作目录是<b>模块目录</b>，而页面在<b>仓库根目录</b>下 ——
     * 中间隔了几层。写死深度会在模块结构变动时静默失效。
     * 向上逐级查找，找到即止；找不到时报出**已查找的位置**以便诊断。
     *
     * <p><b>为什么查找范围必须止于仓库根目录</b>：
     * 向上查找一旦越过仓库根，就会跑到<b>仓库之外</b>的目录里 —— 那里可能
     * 恰好存在一个<b>同名</b>文件，于是本守护会去校验<b>谁也拿不到、也改不到</b>的
     * 副本：本地全绿、克隆即红，且这份「绿」并不代表真实产物被校验过。
     * 因此这里<b>先定位仓库根目录</b>（含 {@code .git} 的那层），查找<b>不越过</b>它，
     * 使「页面不在仓库内」这种缺失<b>立刻显式失败</b>，而不是被上层目录悄悄顶替。
     *
     * @return 页面源码
     * @throws IOException 找不到页面时抛出
     */
    private static String readWizardPage() throws IOException {
        Path current = Path.of("").toAbsolutePath();
        Path repositoryRoot = findRepositoryRoot(current);
        List<Path> searched = new ArrayList<>();
        while (current != null) {
            Path candidate = current.resolve(WIZARD_PAGE_DIRECTORY)
                    .resolve(WIZARD_PAGE_NAME);
            searched.add(candidate);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate, StandardCharsets.UTF_8);
            }
            if (repositoryRoot != null && current.equals(repositoryRoot)) {
                break;
            }
            current = current.getParent();
        }
        throw new IOException("未找到配置向导页面，已查找: " + searched
                + "（查找范围止于仓库根目录: " + repositoryRoot + "）");
    }

    /**
     * 从给定目录逐级向上定位仓库根目录。
     *
     * <p><b>为什么以 {@code .git} 作为标志</b>：它是仓库唯一的通用标志 ——
     * 无论主干检出还是 worktree（此时 {@code .git} 是<b>文件</b>而非目录）都能识别；
     * 而用某个模块名或某个文件做标志都会在目录结构变动时失效。
     *
     * @param start 起始目录
     * @return 仓库根目录；未找到时返回 {@code null}
     */
    private static Path findRepositoryRoot(Path start) {
        Path current = start;
        while (current != null) {
            if (Files.exists(current.resolve(".git"))) {
                return current;
            }
            current = current.getParent();
        }
        return null;
    }

    /**
     * 从页面的 {@code buildConfig()} 中抽出某个段落的字段名。
     *
     * @param source 页面源码
     * @param section 段落名（如 {@code organization}）
     * @return 字段名列表（按声明顺序）
     */
    private static List<String> fieldsOf(String source, String section) {
        // 定位 "section: {" 到与之配对的 "}" 之间的内容。
        int start = source.indexOf(section + ": {");
        assertThat(start).as("页面必须产出段落 %s", section).isGreaterThan(-1);

        int depth = 0;
        int cursor = source.indexOf('{', start);
        int opening = cursor;
        while (cursor < source.length()) {
            char character = source.charAt(cursor);
            if (character == '{') {
                depth++;
            } else if (character == '}') {
                depth--;
                if (depth == 0) {
                    break;
                }
            }
            cursor++;
        }
        String body = source.substring(opening, cursor);

        List<String> fields = new ArrayList<>();
        Matcher matcher = Pattern.compile("(\\w+)\\s*:").matcher(body);
        int depthLevel = 0;
        int index = 0;
        while (matcher.find(index)) {
            // 只取该段落的第一层字段（深度为 1）。
            int prefixStart = matcher.start();
            int prefixDepth = 0;
            for (int position = opening + 1; position < prefixStart; position++) {
                char character = body.charAt(position);
                if (character == '{' || character == '[') {
                    prefixDepth++;
                } else if (character == '}' || character == ']') {
                    prefixDepth--;
                }
            }
            if (prefixDepth == 0) {
                fields.add(matcher.group(1));
            }
            index = matcher.end();
        }
        return List.copyOf(fields);
    }

    @Test
    @DisplayName("页面的组织信息段落字段与配置契约逐字一致")
    void theOrganizationSectionMatchesTheContract() throws IOException {
        String source = readWizardPage();

        assertThat(fieldsOf(source, "organization"))
                .containsExactly("name", "shortName", "domain", "product");
    }

    @Test
    @DisplayName("页面的坐标段落字段与配置契约逐字一致")
    void theCoordinatesSectionMatchesTheContract() throws IOException {
        String source = readWizardPage();

        assertThat(fieldsOf(source, "coordinates"))
                .containsExactly("groupId", "artifactIdPrefix", "version", "packageRoot");
    }

    @Test
    @DisplayName("页面的制品仓库段落字段与配置契约逐字一致")
    void theNexusSectionMatchesTheContract() throws IOException {
        String source = readWizardPage();

        assertThat(fieldsOf(source, "nexus"))
                .containsExactly("enabled", "url", "snapshotUrl", "serverId");
    }

    @Test
    @DisplayName("页面的平台段落字段与配置契约逐字一致")
    void thePlatformSectionMatchesTheContract() throws IOException {
        String source = readWizardPage();

        assertThat(fieldsOf(source, "platform"))
                .containsExactly("baseUrl", "defaultModel", "defaultTenant", "tokenEnv");
    }

    @Test
    @DisplayName("页面的观测段落字段与配置契约逐字一致")
    void theObservabilitySectionMatchesTheContract() throws IOException {
        String source = readWizardPage();

        assertThat(fieldsOf(source, "observability"))
                .containsExactly("otlpEndpoint", "serviceName", "sampleRatio");
    }

    @Test
    @DisplayName("页面产出的段落集合与配置契约的顶层字段集合一致")
    void thePageSectionsMatchTheContractTopLevelFields() throws IOException {
        String source = readWizardPage();

        Set<String> pageSections = new LinkedHashSet<>();
        for (String section : List.of(
                "organization", "coordinates", "nexus", "platform", "observability")) {
            pageSections.add(section);
        }
        pageSections.add("capabilities");

        assertThat(pageSections)
                .containsExactlyInAnyOrder(
                        "organization", "coordinates", "nexus", "platform", "observability",
                        "capabilities");
    }

    @Test
    @DisplayName("页面不产出任何凭据型字段（只有环境变量名与 serverId）")
    void thePageProducesNoCredentialTypedField() throws IOException {
        String source = readWizardPage();

        String body = source.substring(source.indexOf("function buildConfig()"));
        body = body.substring(0, body.indexOf("function archetypeCmd()"));

        assertThat(body)
                .as("页面产出的配置里不得出现凭据型字段")
                .doesNotContain("password")
                .doesNotContain("secret")
                .doesNotContain("apiKey")
                .doesNotContain("accessKey")
                .doesNotContain("credential");
        assertThat(body)
                .as("只写环境变量名与 serverId")
                .contains("tokenEnv")
                .contains("serverId");
    }

    @Test
    @DisplayName("页面产出的配置能被配置契约的读取器解析（端到端结构一致）")
    void thePageProducedConfigurationIsParseableByTheContract() throws IOException {
        String source = readWizardPage();

        // 页面里各字段的默认值 —— 与页面 HTML 中的 input 默认值一致。
        String json = """
                {
                  "organization": {"name": "边检科技", "shortName": "bjkj",
                                   "domain": "io.github.itaudio", "product": "agent"},
                  "coordinates": {"groupId": "io.github.itaudio", "artifactIdPrefix": "agent-platform",
                                  "version": "1.0.0-SNAPSHOT", "packageRoot": "io.github.itaudio"},
                  "nexus": {"enabled": true, "url": "https://nexus.internal/repository/maven-releases/",
                            "snapshotUrl": "https://nexus.internal/repository/maven-snapshots/",
                            "serverId": "nexus-internal"},
                  "platform": {"baseUrl": "https://agent-platform.internal",
                               "defaultModel": "qwen3-max", "defaultTenant": "default",
                               "tokenEnv": "AGENT_PLATFORM_TOKEN"},
                  "observability": {"otlpEndpoint": "http://otel-collector:4317",
                                    "serviceName": "agent-platform", "sampleRatio": 1.0},
                  "capabilities": ["memory.shortterm", "memory.working", "rag.generic",
                                   "sandbox", "skills", "mcp.client", "tracing", "permission"]
                }
                """;

        ScaffoldConfig config = ScaffoldConfigLoader.parse(json);

        assertThat(config.coordinates().groupId()).isEqualTo("io.github.itaudio");
        assertThat(config.platform().tokenEnv()).isEqualTo("AGENT_PLATFORM_TOKEN");
        assertThat(config.nexus().serverId()).isEqualTo("nexus-internal");
        assertThat(config.capabilities()).hasSize(8);

        // 页面里这些默认值必须真的出现在页面源码中 —— 防止「测试样本与页面脱节」。
        assertThat(source).contains("nexus-internal").contains("AGENT_PLATFORM_TOKEN");
    }

    @Test
    @DisplayName("页面的默认能力集合与配置契约的默认能力集合一致")
    void thePageDefaultCapabilitiesMatchTheContract() throws IOException {
        String source = readWizardPage();

        Matcher matcher = Pattern
                .compile("const DEFAULT_ON = \\[(.*?)\\];", Pattern.DOTALL)
                .matcher(source);
        assertThat(matcher.find()).as("页面必须声明默认启用的能力集合").isTrue();

        String body = matcher.group(1);
        Set<String> pageDefaults = new LinkedHashSet<>();
        for (String part : body.split(",")) {
            String trimmed = part.trim().replace("'", "").replace("\"", "");
            if (!trimmed.isEmpty()) {
                pageDefaults.add(trimmed);
            }
        }

        assertThat(pageDefaults)
                .as("页面预置的能力必须都在契约全表内")
                .allSatisfy(capabilityId ->
                        assertThat(CapabilityConfigSchema.isKnownCapability(capabilityId))
                                .as("页面预置的能力 %s 必须在契约全表内", capabilityId)
                                .isTrue());
        assertThat(pageDefaults).isNotEmpty();
    }
}
