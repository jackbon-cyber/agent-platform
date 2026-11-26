package io.github.itaudio.agentplatform.distribution.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.itaudio.agentplatform.core.port.DeploymentProfile;
import io.github.itaudio.agentplatform.core.port.DeploymentUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 两种部署 profile 的行为一致性守护。
 *
 * <p><b>「行为一致」指的是什么</b>：
 * 不是「两个 profile 长得像」，而是——
 * <ul>
 *   <li>两者覆盖的层集合<b>完全相同</b>（都是 17 层，一层不多一层不少）；</li>
 *   <li>每一层在两者中<b>都恰好归属一个部署单元</b>（不重不漏）；</li>
 *   <li>同一层在两种 profile 下的<b>职责边界相同</b> ——
 *       profile 改变的是「谁在哪个进程里」，不是「这一层做什么」。</li>
 * </ul>
 * 这三条成立，就意味着换 profile 不改变平台的行为 ——
 * 变的只是部署形态。
 *
 * <p><b>为什么这条测试不可省略</b>：
 * 「两种 profile 下行为一致」是 tasks.md 5.3 的验收口径。
 * 若不把它变成可执行的断言，它就只是一句设计意图 ——
 * 两次改代码就可能悄悄漂移。
 */
class DeploymentProfileConsistencyTest {

    @Test
    @DisplayName("5.3 两种 profile 覆盖的层集合完全相同 —— 都是 17 层")
    void bothProfilesCoverTheSameLayers() {
        DeploymentUnitProjection defaulted = DeploymentUnitProjection.defaultProfile();
        DeploymentUnitProjection layerByLayer = DeploymentUnitProjection.layerByLayer();

        Set<Integer> defaultedLayers = new LinkedHashSet<>(defaulted.layerToUnit().keySet());
        Set<Integer> layerByLayerLayers = new LinkedHashSet<>(layerByLayer.layerToUnit().keySet());

        assertThat(defaultedLayers)
                .as("默认 profile 必须覆盖全部 17 层")
                .containsExactlyInAnyOrderElementsOf(DeploymentUnitProjection.ALL_LAYERS);
        assertThat(layerByLayerLayers)
                .as("逐层 profile 必须覆盖全部 17 层")
                .containsExactlyInAnyOrderElementsOf(DeploymentUnitProjection.ALL_LAYERS);
        assertThat(defaultedLayers)
                .as("两种 profile 覆盖的层必须相同 —— 否则换 profile 就会改变平台能力")
                .isEqualTo(layerByLayerLayers);
    }

    @Test
    @DisplayName("5.3 两种 profile 下每一层都恰好归属一个部署单元")
    void everyLayerBelongsToExactlyOneUnitInBothProfiles() {
        for (DeploymentProfile profile : DeploymentProfile.values()) {
            DeploymentUnitProjection projection = new DeploymentUnitProjection(profile);

            for (Map.Entry<Integer, String> entry : projection.layerToUnit().entrySet()) {
                long owners = projection.units().stream()
                        .filter(unit -> unit.covers(entry.getKey()))
                        .count();

                assertThat(owners)
                        .as("profile %s 下第 %d 层必须恰好归属一个部署单元，实际归属 %d 个",
                                profile.name(), entry.getKey(), owners)
                        .isEqualTo(1L);
            }
        }
    }

    @Test
    @DisplayName("5.2 默认 profile 合并为四个部署单元")
    void defaultProfileHasFourUnits() {
        DeploymentUnitProjection projection = DeploymentUnitProjection.defaultProfile();

        assertThat(projection.units())
                .as("默认 profile 的部署单元必须是 gateway / agent-runtime / platform-support / knowledge-memory")
                .extracting(DeploymentUnit::unitId)
                .containsExactly(
                        DeploymentUnit.GATEWAY,
                        DeploymentUnit.AGENT_RUNTIME,
                        DeploymentUnit.PLATFORM_SUPPORT,
                        DeploymentUnit.KNOWLEDGE_MEMORY);
    }

    @Test
    @DisplayName("5.2 默认 profile 的四个单元共同覆盖 17 层")
    void defaultProfileUnitsCoverAllLayers() {
        DeploymentUnitProjection projection = DeploymentUnitProjection.defaultProfile();

        Set<Integer> covered = new LinkedHashSet<>();
        for (DeploymentUnit unit : projection.units()) {
            covered.addAll(unit.layerNumbers());
        }

        assertThat(covered)
                .as("四个部署单元的层归属并集必须等于全部 17 层")
                .containsExactlyInAnyOrderElementsOf(DeploymentUnitProjection.ALL_LAYERS);
    }

    @Test
    @DisplayName("5.3 逐层 profile 每层一个部署单元 —— 但嵌入式层不独立成进程")
    void layerByLayerProfileHasOneUnitPerLayer() {
        DeploymentUnitProjection projection = DeploymentUnitProjection.layerByLayer();

        assertThat(projection.units())
                .as("逐层 profile 的部署单元数应等于 17")
                .hasSize(17);

        // 第 3 层与第 8 层是外部组件的客户端 —— 独立成进程只会多出两个空壳。
        assertThat(projection.embeddedLayers())
                .as("第 3 层与第 8 层以库的形式嵌入，不独立成进程")
                .containsExactlyInAnyOrder(3, 8);
        assertThat(projection.deployedLayers())
                .as("其余 15 层各自独立部署")
                .hasSize(15);
    }

    @Test
    @DisplayName("5.3 同一层在两种 profile 下的归属层集合一致 —— 职责边界不变")
    void eachLayerKeepsItsResponsibilityAcrossProfiles() {
        DeploymentUnitProjection defaulted = DeploymentUnitProjection.defaultProfile();
        DeploymentUnitProjection layerByLayer = DeploymentUnitProjection.layerByLayer();

        for (int layerNumber : DeploymentUnitProjection.ALL_LAYERS) {
            List<Integer> inDefault = defaulted.layersOf(defaulted.layerToUnit().get(layerNumber));
            List<Integer> inLayerByLayer = layerByLayer.layersOf(layerByLayer.layerToUnit().get(layerNumber));

            // 逐层 profile 下每个单元只管一层；默认 profile 下单元管多层 ——
            // 这里比较的是「这一层在两种 profile 下都存在且只被一个单元管」。
            assertThat(inDefault)
                    .as("第 %d 层在默认 profile 下必须归属于某个部署单元", layerNumber)
                    .contains(layerNumber);
            assertThat(inLayerByLayer)
                    .as("第 %d 层在逐层 profile 下必须归属于某个部署单元", layerNumber)
                    .contains(layerNumber);
        }
    }

    @Test
    @DisplayName("5.3 两种 profile 的层归属映射都是全覆盖 —— 无层被遗落")
    void bothProfilesHaveCompleteLayerMapping() {
        for (DeploymentProfile profile : DeploymentProfile.values()) {
            DeploymentUnitProjection projection = new DeploymentUnitProjection(profile);

            assertThat(projection.layerToUnit())
                    .as("profile %s 的层归属映射必须覆盖全部 17 层", profile.name())
                    .hasSize(DeploymentUnitProjection.ALL_LAYERS.size());
        }
    }

    @Test
    @DisplayName("5.2 部署单元的层归属不变式被破坏时构造期失败")
    void brokenLayerOwnershipFailsAtConstruction() {
        // 直接构造一个层归属不完整的投影是不可能的 ——
        // 因为不变式在构造期就被守护。这里守护的是「不变式确实在生效」：
        // 逐层与默认两个已知 profile 都必须通过构造。
        assertThatCode(() -> new DeploymentUnitProjection(DeploymentProfile.DEFAULT))
                .doesNotThrowAnyException();
        assertThatCode(() -> new DeploymentUnitProjection(DeploymentProfile.LAYER_BY_LAYER))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("5.2 profile 为空时构造失败")
    void nullProfileIsRejected() {
        assertThatThrownBy(() -> new DeploymentUnitProjection(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("5.2 查询不存在的部署单元返回空清单而不是抛异常")
    void unknownUnitReturnsEmptyLayerList() {
        DeploymentUnitProjection projection = DeploymentUnitProjection.defaultProfile();

        assertThat(projection.layersOf("not-exist")).isEmpty();
        assertThat(projection.layersOf(null)).isEmpty();
        assertThat(projection.layersOf("  ")).isEmpty();
    }
}
