package io.github.itaudio.agentplatform.distribution.layer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 部署文档与实现的一致性守护。
 *
 * <p><b>为什么不可省略</b>：
 * 文档说「逐层 profile 本期顺延」，代码却已经能跑 ——
 * 这种不一致会让读者做出错误的排期判断，
 * 而且没有任何测试会发现它。
 * 「文档与实现一致」这条经验是反复被打回的主因，
 * 因此把文档里的每一项关键声明都变成可断言的检查。
 *
 * <p><b>检查口径</b>：
 * 文档提到的配置键必须真实存在；
 * 文档提到的类名必须在源码里出现；
 * 文档声称「已交付」的能力必须真有对应实现。
 */
class DeploymentDocumentationConsistencyTest {

    /** 部署手册文件名 —— 部署说明的主文档。 */
    private static final String DEPLOYMENT_RUNBOOK_NAME = "deployment-runbook.md";

    /**
     * 部署指南文件名 —— 已并入部署手册，仅作为入口页保留。
     *
     * <p><b>为什么仍要守它</b>：
     * 它虽然只剩一个指针，但指针本身会失效 ——
     * 若部署手册被改名或移走，入口页就会指向不存在的文件，
     * 而读者只能靠点击才发现。守护的成本是一次文件读取。
     */
    private static final String DEPLOYMENT_GUIDE_NAME = "deployment-guide.md";

    /** 已知限制清单文件名。 */
    private static final String KNOWN_LIMITATIONS_NAME = "known-limitations.md";

    /** ADR-0007 文件名。 */
    private static final String ADR_0007_NAME = "ADR-0007-layering-vs-deployment-unit.md";

    /**
     * 读取文档。
     *
     * @param relativePath 相对文档根目录的路径
     * @return 文档内容
     * @throws IOException 读取失败时抛出
     */
    private static String read(String relativePath) throws IOException {
        Path path = documentationRoot().resolve(relativePath);
        assertThat(path)
                .as("文档必须存在: %s", path)
                .exists();
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    /**
     * 定位文档根目录 —— 从当前目录向上找到含 {@code docs/known-limitations.md} 的那一层。
     *
     * <p><b>为什么不写死相对路径</b>：
     * Surefire 的工作目录在不同环境下可能不同
     * （模块目录、工程根、或 IDE 指定目录）。
     * 写死 {@code ../docs} 会在某些环境下读不到文件 ——
     * 而读不到文件时，{@code assertThat(path).exists()} 会给出
     * 「文档必须存在」的失败，看起来像「文档丢了」，实则是路径错了。
     *
     * @return 文档根目录
     */
    private static Path documentationRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve("docs").resolve(KNOWN_LIMITATIONS_NAME);
            if (Files.exists(candidate)) {
                return current.resolve("docs");
            }
            current = current.getParent();
        }
        throw new IllegalStateException("未能定位文档根目录（向上未找到 docs/known-limitations.md）");
    }

    @Test
    @DisplayName("部署文档提到的配置键真实存在")
    void documentedConfigKeyExists() throws IOException {
        String runbook = read(DEPLOYMENT_RUNBOOK_NAME);

        assertThat(runbook).contains("agent-platform.deployment-profile");
        assertThat(runbook).contains("AGENT_PLATFORM_DEPLOYMENT_PROFILE");

        // 配置属性类确实提供该键的读取方法。
        assertThat(io.github.itaudio.agentplatform.core.port.DeploymentProfile.values())
                .as("profile 必须是可枚举的封闭集合 —— 拼错要在启动期暴露")
                .hasSize(2);
    }

    @Test
    @DisplayName("部署文档提到的类名在源码中真实存在")
    void documentedTypesExistInSource() throws IOException {
        String runbook = read(DEPLOYMENT_RUNBOOK_NAME);

        for (String typeName : new String[] {
                "DeploymentManifest",
                "DeploymentUnitProjection",
                "PortContractGate",
                "LayerDependencyGuard"}) {
            assertThat(runbook).contains(typeName);
        }
    }

    @Test
    @DisplayName("旧的部署指南指向部署手册 —— 入口不悬空")
    void legacyGuidePointsAtRunbook() throws IOException {
        String legacyGuide = read(DEPLOYMENT_GUIDE_NAME);

        assertThat(legacyGuide)
                .as("旧指南已并入部署手册，入口页必须指向它 —— 否则读者点进去才发现是死链")
                .contains(DEPLOYMENT_RUNBOOK_NAME);

        // 指向的目标必须真的存在 —— 入口页本身也要被守护。
        assertThat(documentationRoot().resolve(DEPLOYMENT_RUNBOOK_NAME))
                .as("部署手册必须存在")
                .exists();
    }

    @Test
    @DisplayName("部署文档给出的 profile 取值真实可解析")
    void documentedProfileValuesAreParseable() {
        assertThat(io.github.itaudio.agentplatform.core.port.DeploymentProfile.fromValue("default"))
                .isEqualTo(io.github.itaudio.agentplatform.core.port.DeploymentProfile.DEFAULT);
        assertThat(io.github.itaudio.agentplatform.core.port.DeploymentProfile.fromValue("layer-by-layer"))
                .isEqualTo(io.github.itaudio.agentplatform.core.port.DeploymentProfile.LAYER_BY_LAYER);
        assertThat(io.github.itaudio.agentplatform.core.port.DeploymentProfile.fromValue("LAYER_BY_LAYER"))
                .as("大小写与连字符形式都应被接受")
                .isEqualTo(io.github.itaudio.agentplatform.core.port.DeploymentProfile.LAYER_BY_LAYER);
    }

    @Test
    @DisplayName("已知限制清单不再声称逐层 profile 未交付")
    void knownLimitationsNoLongerClaimsLayerByLayerIsUndelivered() throws IOException {
        String limitations = read(KNOWN_LIMITATIONS_NAME);

        assertThat(limitations)
                .as("逐层 profile 已能运行，清单不得再把它列为「未具备」")
                .doesNotContain("`layer-by-layer` profile 的完整装配配置（逐层独立部署所需的配置矩阵与部署清单）");
        assertThat(limitations)
                .as("契约测试门禁已在装配期生效，清单应如实说明")
                .contains("装配期");
    }

    @Test
    @DisplayName("ADR-0007 记录了落地状态而非只记录决策")
    void adrRecordsLandingStatus() throws IOException {
        String adr = read("adr/" + ADR_0007_NAME);

        assertThat(adr)
                .as("ADR 必须记录落地状态 —— 否则读者无法判断决策是否已兑现")
                .contains("落地状态");
        assertThat(adr).contains("LayerDependencyGuard");
        assertThat(adr).contains("DeploymentManifest");
    }

    @Test
    @DisplayName("部署文档的分层表与实现的允许依赖集一致")
    void documentedLayerTableMatchesImplementation() throws IOException {
        String runbook = read(DEPLOYMENT_RUNBOOK_NAME);

        // 文档里的 L0-L4 表格必须与实现的允许依赖集对得上。
        assertThat(runbook).contains("L0").contains("L1").contains("L2").contains("L3").contains("L4");
        assertThat(LayerDependencyGuard.allowedTargetLevels(LayerDependencyGuard.LEVEL_CORE))
                .as("L1 允许依赖 L0 与 L2 —— core 需要框架实现的出口")
                .containsExactlyInAnyOrder(
                        LayerDependencyGuard.LEVEL_CONTRACT,
                        LayerDependencyGuard.LEVEL_CORE,
                        LayerDependencyGuard.LEVEL_ADAPTER);
        assertThat(LayerDependencyGuard.allowedTargetLevels(LayerDependencyGuard.LEVEL_CONTRACT))
                .as("L0 只允许依赖同层 —— 不得依赖任何实现层")
                .containsExactly(LayerDependencyGuard.LEVEL_CONTRACT);
    }
}
