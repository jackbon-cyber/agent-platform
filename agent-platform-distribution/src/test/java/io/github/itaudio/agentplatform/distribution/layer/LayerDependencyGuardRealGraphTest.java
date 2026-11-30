package io.github.itaudio.agentplatform.distribution.layer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * 分层依赖守护对<b>真实模块依赖图</b>的守护。
 *
 * <p><b>为什么必须读真实的 pom.xml 而不是读一份声明文件</b>：
 * 一份独立维护的「依赖声明清单」很快就会与真实的 pom 漂移 ——
 * 漂移之后，这道守护守护的是一个已经不存在的图形，
 * 越层依赖照样能溜过去。
 * 直接解析真实 pom，守护才始终对着现状。
 *
 * <p><b>为什么不用 maven-model 解析</b>：
 * 本模块只依赖 core + JDK。引入 {@code org.apache.maven:maven-model}
 * 会把一整套 Maven 依赖树带进交付物 —— 为了读几个 XML 元素不值得。
 * pom 的结构在受控范围内，用 JDK 自带的 DOM 解析足够。
 */
class LayerDependencyGuardRealGraphTest {

    /** 工程根目录 —— 由本模块 pom 的位置推导。 */
    private static final Path PROJECT_ROOT = locateProjectRoot();

    /** 需要被检查的平台模块。 */
    private static final List<String> PLATFORM_MODULES = List.of(
            "agent-platform-spi",
            "agent-platform-spec",
            "agent-platform-adapter",
            "agent-platform-core",
            "agent-platform-runtime",
            "agent-platform-server",
            "agent-platform-starter",
            "agent-platform-config",
            "agent-platform-bi",
            "agent-platform-e2e",
            "agent-platform-distribution",
            "agent-platform-loop",
            "agent-platform-loop-demo");

    @Test
    @DisplayName("分层依赖 真实模块依赖图无越层依赖")
    void realModuleGraphHasNoLayerViolation() {
        Map<String, List<String>> graph = readRealDependencyGraph();

        assertThat(graph)
                .as("必须能读到真实依赖图 —— 读不到时这道守护就成了空断言")
                .isNotEmpty();

        List<String> violations = LayerDependencyGuard.validate(graph);

        assertThat(violations)
                .as("真实依赖图出现越层依赖或环:\n%s", String.join("\n", violations))
                .isEmpty();
    }

    @Test
    @DisplayName("分层依赖 参与检查的模块都已登记依赖等级")
    void allCheckedModulesAreRegistered() {
        for (String module : PLATFORM_MODULES) {
            assertThat(LayerDependencyGuard.isRegistered(module))
                    .as("模块 %s 未在 LayerDependencyGuard 中登记依赖等级 —— 新增模块必须登记", module)
                    .isTrue();
        }
    }

    @Test
    @DisplayName("分层依赖 契约层不依赖任何实现层模块")
    void contractLayerDependsOnNoImplementationModule() {
        Map<String, List<String>> graph = readRealDependencyGraph();

        for (String contractModule : List.of("agent-platform-spi", "agent-platform-spec")) {
            List<String> targets = graph.getOrDefault(contractModule, List.of());
            List<String> implementationTargets = targets.stream()
                    .map(LayerDependencyGuard::normalizeModuleName)
                    .filter(target -> LayerDependencyGuard.isRegistered(target))
                    .filter(target -> LayerDependencyGuard.levelOf(target) != LayerDependencyGuard.LEVEL_CONTRACT)
                    .toList();

            assertThat(implementationTargets)
                    .as("%s 是 L0 契约层，不得依赖任何实现层模块（否则契约就绑死在实现上）", contractModule)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("分层依赖 适配层是唯一允许直接引用厂商 SDK 的层")
    void onlyAdapterLayerReferencesVendorSdk() {
        Map<String, List<String>> graph = readRealDependencyGraph();

        List<String> vendorModules = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : graph.entrySet()) {
            for (String target : entry.getValue()) {
                if (isVendorSdkArtifact(target)) {
                    vendorModules.add(entry.getKey() + " -> " + target);
                }
            }
        }

        assertThat(vendorModules)
                .as("厂商 SDK 只允许出现在适配层 —— 契约层引用它等于把实现写进契约")
                .allSatisfy(edge -> assertThat(edge).startsWith("agent-platform-adapter -> "));
    }

    @Test
    @DisplayName("分层依赖 越层依赖会被守护识别 —— 守护本身有牙")
    void guardDetectsLayerViolation() {
        Map<String, List<String>> violating = Map.of(
                "agent-platform-spi", List.of("agent-platform-core"),
                "agent-platform-core", List.of("agent-platform-adapter"));

        List<String> violations = LayerDependencyGuard.validate(violating);

        assertThat(violations)
                .as("L0 依赖 L1 是典型的越层依赖，必须被识别")
                .isNotEmpty()
                .anySatisfy(violation ->
                        assertThat(violation).contains("spi").contains("core"));
    }
    @Test
    @DisplayName("分层依赖 同等级内部的环也会被识别")
    void guardDetectsCycleWithinSameLevel() {
        Map<String, List<String>> cyclic = Map.of(
                "agent-platform-runtime", List.of("agent-platform-server"),
                "agent-platform-server", List.of("agent-platform-runtime"));

        List<String> violations = LayerDependencyGuard.validate(cyclic);

        assertThat(violations)
                .as("同等级内部的环不触发越层判定，但同样要让模块边界失效")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation).contains("成环"));
    }

    @Test
    @DisplayName("分层依赖 合法的向下依赖不报违规")
    void legalDownwardDependencyProducesNoViolation() {
        Map<String, List<String>> legal = Map.of(
                "agent-platform-core", List.of("agent-platform-spi", "agent-platform-adapter"),
                "agent-platform-server", List.of("agent-platform-core", "agent-platform-runtime"),
                "agent-platform-bi", List.of("agent-platform-spi", "agent-platform-adapter"));

        assertThat(LayerDependencyGuard.validate(legal)).isEmpty();
    }

    // ---- 夹具 ------------------------------------------------------------------------

    /**
     * 判断某制品是否属于厂商 SDK。
     *
     * @param artifactId 制品标识
     * @return 属于厂商 SDK 时为 {@code true}
     */
    private static boolean isVendorSdkArtifact(String artifactId) {
        return artifactId.startsWith("io.agentscope:")
                || artifactId.startsWith("org.apache.rocketmq:")
                || artifactId.startsWith("org.apache.kafka:")
                || artifactId.startsWith("com.alibaba.nacos:");
    }

    /**
     * 读取真实的模块依赖图 —— 直接解析各模块 pom.xml。
     *
     * @return 模块名 → 它直接依赖的平台模块清单
     */
    private static Map<String, List<String>> readRealDependencyGraph() {
        Map<String, List<String>> graph = new LinkedHashMap<>();
        for (String module : PLATFORM_MODULES) {
            Path pom = PROJECT_ROOT.resolve(module).resolve("pom.xml");
            if (!Files.exists(pom)) {
                continue;
            }
            graph.put(module, readPlatformDependencies(pom));
        }
        return graph;
    }

    /**
     * 从 pom.xml 中读取该模块直接依赖的平台模块。
     *
     * @param pom pom 文件路径
     * @return 平台模块标识清单
     */
    private static List<String> readPlatformDependencies(Path pom) {
        Element document = parsePom(pom);
        List<String> dependencies = new ArrayList<>();
        NodeList dependencyNodes = document.getElementsByTagName("dependency");
        for (int index = 0; index < dependencyNodes.getLength(); index++) {
            Node node = dependencyNodes.item(index);
            if (!(node instanceof Element dependency)) {
                continue;
            }
            String groupId = childText(dependency, "groupId");
            String artifactId = childText(dependency, "artifactId");
            if (!"io.github.itaudio.agentplatform".equals(groupId)) {
                continue;
            }
            // 父 pom 本身不是依赖。
            if ("agent-platform-parent".equals(artifactId)) {
                continue;
            }
            dependencies.add(artifactId);
        }
        return dependencies;
    }

    /**
     * 解析 pom.xml 得到根元素。
     *
     * @param pom pom 文件路径
     * @return 根元素
     */
    private static Element parsePom(Path pom) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // 禁用外部实体 —— pom 是仓库内受控文件，但解析器仍应按最小权限配置。
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            return factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalStateException("解析 pom 失败: " + pom, e);
        }
    }

    /**
     * 取子元素的文本内容。
     *
     * @param parent 父元素
     * @param tagName 子元素名
     * @return 文本内容；子元素不存在时返回空串
     */
    private static String childText(Element parent, String tagName) {
        NodeList children = parent.getElementsByTagName(tagName);
        if (children.getLength() == 0) {
            return "";
        }
        return children.item(0).getTextContent().trim();
    }

    /**
     * 定位工程根目录 —— 由本模块 pom 的位置向上找带 {@code <modules>} 的父 pom。
     *
     * @return 工程根目录
     */
    private static Path locateProjectRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve("pom.xml");
            if (Files.exists(candidate)) {
                try {
                    Element root = parsePom(candidate);
                    if (root.getElementsByTagName("modules").getLength() > 0) {
                        return current;
                    }
                } catch (RuntimeException ignored) {
                    // 继续向上找 —— 中途的 pom 解析失败不代表它不是根 pom。
                }
            }
            current = current.getParent();
        }
        throw new IllegalStateException("未能定位工程根目录");
    }
}
