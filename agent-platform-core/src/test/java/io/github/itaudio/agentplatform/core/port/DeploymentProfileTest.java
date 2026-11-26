package io.github.itaudio.agentplatform.core.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 部署单元 profile 的契约测试。
 */
class DeploymentProfileTest {

    @Test
    @DisplayName("部署 profile 默认 profile 覆盖全部 17 层且不重复")
    void defaultProfileCoversAllLayersExactlyOnce() {
        List<DeploymentUnit> units = DeploymentUnit.unitsOf(DeploymentProfile.DEFAULT);

        Set<Integer> covered = new HashSet<>();
        for (DeploymentUnit unit : units) {
            for (int layerNumber : unit.layerNumbers()) {
                assertThat(covered.add(layerNumber))
                        .as("第 %s 层被多个部署单元覆盖", layerNumber)
                        .isTrue();
            }
        }

        // 17 层全部覆盖 —— 少一层意味着某个能力在部署时无处安放。
        assertThat(covered).hasSize(17);
        for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
            assertThat(covered).contains(layerNumber);
        }
    }

    @Test
    @DisplayName("部署 profile 第 3/8 层为嵌入式 归入使用它们的部署单元")
    void messageBusAndModelLayersAreEmbeddedNotStandalone() {
        List<DeploymentUnit> units = DeploymentUnit.unitsOf(DeploymentProfile.DEFAULT);

        // 第 3 层（消息队列客户端）与第 8 层（模型客户端）是外部组件的适配器，
        // 独立部署它们没有隔离收益 —— 只多一套部署与网络策略。
        assertThat(DeploymentUnit.EMBEDDED_LAYERS).containsExactly(3, 8);

        for (DeploymentUnit unit : units) {
            assertThat(unit.deployedLayers())
                    .as("第 3/8 层不应出现在独立部署清单里")
                    .doesNotContain(3, 8);
        }

        Map<Integer, String> mapping = DeploymentUnit.layerToUnitOf(DeploymentProfile.DEFAULT);
        // 第 8 层（模型）归网关单元，第 3 层（消息队列）归运行时单元。
        assertThat(mapping.get(3)).isEqualTo(DeploymentUnit.AGENT_RUNTIME);
        assertThat(mapping.get(8)).isEqualTo(DeploymentUnit.GATEWAY);
    }

    @Test
    @DisplayName("部署 profile 默认 profile 合并为四个部署单元")
    void defaultProfileMergesIntoFourUnits() {
        List<DeploymentUnit> units = DeploymentUnit.unitsOf(DeploymentProfile.DEFAULT);

        assertThat(units).hasSize(4);
        assertThat(units).extracting(DeploymentUnit::unitId)
                .containsExactly(
                        DeploymentUnit.GATEWAY,
                        DeploymentUnit.AGENT_RUNTIME,
                        DeploymentUnit.PLATFORM_SUPPORT,
                        DeploymentUnit.KNOWLEDGE_MEMORY);
        assertThat(DeploymentProfile.DEFAULT.coveredLayerCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("部署 profile 逐层 profile 每层一个部署单元")
    void layerByLayerProfileCreatesOneUnitPerLayer() {
        List<DeploymentUnit> units = DeploymentUnit.unitsOf(DeploymentProfile.LAYER_BY_LAYER);

        assertThat(units).hasSize(17);
        for (int layerNumber = 1; layerNumber <= 17; layerNumber++) {
            DeploymentUnit unit = units.get(layerNumber - 1);
            // 嵌入式层（第 3/8 层）不独立成进程，但仍归属本层单元。
            if (DeploymentUnit.EMBEDDED_LAYERS.contains(layerNumber)) {
                assertThat(unit.deployedLayers()).isEmpty();
                assertThat(unit.embeddedLayers()).containsExactly(layerNumber);
            } else {
                assertThat(unit.deployedLayers()).containsExactly(layerNumber);
                assertThat(unit.embeddedLayers()).isEmpty();
            }
            // 无论哪种归属，层号只出现一次。
            assertThat(unit.layerNumbers()).containsExactly(layerNumber);
        }
        assertThat(DeploymentProfile.LAYER_BY_LAYER.layerByLayer()).isTrue();
        assertThat(DeploymentProfile.DEFAULT.layerByLayer()).isFalse();
    }

    @Test
    @DisplayName("部署 profile 两种 profile 的层覆盖范围完全一致")
    void bothProfilesCoverIdenticalLayerSets() {
        Map<Integer, String> defaultMapping = DeploymentUnit.layerToUnitOf(DeploymentProfile.DEFAULT);
        Map<Integer, String> layerMapping = DeploymentUnit.layerToUnitOf(DeploymentProfile.LAYER_BY_LAYER);

        // 部署单元怎么切是打包决策 —— 但**层本身不能变**。
        // 两个 profile 的层集合必须一致，否则「代码结构是 17 层」这句话就是假的。
        assertThat(defaultMapping.keySet()).isEqualTo(layerMapping.keySet());
        assertThat(defaultMapping).hasSize(17);
    }

    @Test
    @DisplayName("部署 profile 按标识解析 支持空值与大小写与连字符")
    void profileResolvesFromValue() {
        assertThat(DeploymentProfile.fromValue(null)).isEqualTo(DeploymentProfile.DEFAULT);
        assertThat(DeploymentProfile.fromValue("  ")).isEqualTo(DeploymentProfile.DEFAULT);
        assertThat(DeploymentProfile.fromValue("default")).isEqualTo(DeploymentProfile.DEFAULT);
        assertThat(DeploymentProfile.fromValue("layer-by-layer"))
                .isEqualTo(DeploymentProfile.LAYER_BY_LAYER);
        assertThat(DeploymentProfile.fromValue("LAYER_BY_LAYER"))
                .isEqualTo(DeploymentProfile.LAYER_BY_LAYER);
    }

    @Test
    @DisplayName("部署 profile 未知标识被拒绝而不是静默回退")
    void unknownProfileValueIsRejected() {
        // 静默回退到默认 profile 意味着「拼错了但没人发现」——
        // 装配出的平台看起来正常，只是少了几层能力。
        assertThatThrownBy(() -> DeploymentProfile.fromValue("gateway-only"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gateway-only");
    }

    @Test
    @DisplayName("部署单元 单元覆盖判断与不可变清单")
    void unitCoversLayersAndExposesImmutableList() {
        DeploymentUnit gateway = DeploymentUnit.unitsOf(DeploymentProfile.DEFAULT).get(0);

        assertThat(gateway.covers(1)).isTrue();
        assertThat(gateway.covers(9)).isTrue();
        assertThat(gateway.covers(8)).isTrue();   // 嵌入式层
        assertThat(gateway.covers(10)).isFalse();

        // 返回的清单不可变 —— 调用方拿到的引用不能被用于改动部署单元。
        assertThatThrownBy(() -> gateway.deployedLayers().add(99))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> gateway.layerNumbers().add(99))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
