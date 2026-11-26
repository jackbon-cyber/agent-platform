package io.github.itaudio.agentplatform.distribution.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 部署清单的守护。
 *
 * <p><b>清单要回答的问题</b>：
 * 「我要部署哪些进程、每个进程承载哪些层、某个层归哪个进程」。
 * 这三问有确定答案，清单才有用；
 * 答错了，运维就会起错进程或漏起进程。
 */
class DeploymentManifestTest {

    @Test
    @DisplayName("5.2 默认 profile 单进程清单覆盖全部四个部署单元")
    void defaultSingleProcessHostsAllFourUnits() {
        DeploymentManifest manifest = DeploymentManifest.defaultSingleProcess();

        assertThat(manifest.profile()).isEqualTo(DeploymentProfile.DEFAULT);
        assertThat(manifest.processes()).hasSize(1);
        assertThat(manifest.unitsOfProcess("agent-platform"))
                .containsExactlyInAnyOrder(
                        DeploymentUnit.GATEWAY,
                        DeploymentUnit.AGENT_RUNTIME,
                        DeploymentUnit.PLATFORM_SUPPORT,
                        DeploymentUnit.KNOWLEDGE_MEMORY);
    }

    @Test
    @DisplayName("5.2 默认 profile 四进程清单 —— 每个部署单元一个进程")
    void defaultFourProcessesHostEachUnitSeparately() {
        DeploymentManifest manifest = DeploymentManifest.defaultFourProcesses();

        assertThat(manifest.processes()).hasSize(4);
        for (DeploymentUnit unit : manifest.units()) {
            assertThat(manifest.processHosting(unit.unitId()))
                    .as("部署单元 %s 必须有进程承载", unit.unitId())
                    .isEqualTo(unit.unitId());
        }
    }

    @Test
    @DisplayName("5.3 逐层 profile 清单 —— 17 个进程各承载一层")
    void layerByLayerManifestHasSeventeenProcesses() {
        DeploymentManifest manifest = DeploymentManifest.layerByLayerProcesses();

        assertThat(manifest.processes()).hasSize(17);
        for (DeploymentUnit unit : manifest.units()) {
            assertThat(manifest.unitsOfProcess(unit.unitId()))
                    .as("逐层 profile 下每个单元自成一个进程")
                    .containsExactly(unit.unitId());
        }
    }

    @Test
    @DisplayName("5.3 两种 profile 的清单承载的层集合一致 —— 行为不受打包方式影响")
    void bothManifestsHostTheSameLayerSet() {
        DeploymentManifest defaulted = DeploymentManifest.defaultSingleProcess();
        DeploymentManifest layerByLayer = DeploymentManifest.layerByLayerProcesses();

        assertThat(hostedLayers(defaulted))
                .as("默认 profile 承载的层与逐层 profile 必须相同")
                .isEqualTo(hostedLayers(layerByLayer));
    }

    @Test
    @DisplayName("5.2 有部署单元无人承载时构造失败 —— 缺口不能带到运行期")
    void unhostedUnitFailsAtConstruction() {
        Map<String, List<String>> incomplete = new LinkedHashMap<>();
        // 只承载 gateway，漏掉其余三个单元。
        incomplete.put("agent-platform", List.of(DeploymentUnit.GATEWAY));

        assertThatThrownBy(() -> new DeploymentManifest(DeploymentProfile.DEFAULT, incomplete))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(DeploymentUnit.AGENT_RUNTIME)
                .hasMessageContaining(DeploymentUnit.PLATFORM_SUPPORT)
                .hasMessageContaining(DeploymentUnit.KNOWLEDGE_MEMORY);
    }

    @Test
    @DisplayName("5.2 进程编排为空或 profile 为空时构造失败")
    void invalidConstructionArgumentsAreRejected() {
        assertThatThrownBy(() -> new DeploymentManifest(null, Map.of("p", List.of("gateway"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeploymentManifest(DeploymentProfile.DEFAULT, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DeploymentManifest(DeploymentProfile.DEFAULT, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.2 查询不存在的进程或单元返回空值而不是抛异常")
    void unknownLookupsReturnEmpty() {
        DeploymentManifest manifest = DeploymentManifest.defaultSingleProcess();

        assertThat(manifest.unitsOfProcess("not-exist")).isEmpty();
        assertThat(manifest.unitsOfProcess(null)).isEmpty();
        assertThat(manifest.processHosting("not-exist")).isEmpty();
        assertThat(manifest.processHosting(null)).isEmpty();
    }

    @Test
    @DisplayName("5.2 进程编排不可变 —— 清单不会在运行期被悄悄改掉")
    void processMapIsImmutable() {
        DeploymentManifest manifest = DeploymentManifest.defaultSingleProcess();

        assertThatThrownBy(() -> manifest.processes().put("x", List.of("y")))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    /**
     * 收集清单中被承载的全部层号。
     *
     * @param manifest 部署清单
     * @return 层号集合
     */
    private static java.util.Set<Integer> hostedLayers(DeploymentManifest manifest) {
        java.util.Set<Integer> layers = new java.util.LinkedHashSet<>();
        for (DeploymentUnit unit : manifest.units()) {
            layers.addAll(unit.layerNumbers());
        }
        return layers;
    }
}
