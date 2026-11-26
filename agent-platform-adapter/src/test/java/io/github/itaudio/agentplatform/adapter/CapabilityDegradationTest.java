package io.github.itaudio.agentplatform.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.spec.CapabilityConfigSchema;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 能力降级矩阵的契约测试。
 *
 * <p>降级矩阵必须覆盖能力契约全表（14 项），且标识拼写与
 * {@link CapabilityConfigSchema#CAPABILITY_IDS} 完全一致 —— 拼写漂移会让 core 层
 * 在装配期裁剪错误的能力，因此这里做双向包含断言。
 */
class CapabilityDegradationTest {

    @Test
    void degradationMatrixCoversExactlyTheContractCapabilityIds() {
        Map<String, CapabilityDegradation.Level> matrix = new CapabilityDegradation().degradationMatrix();

        assertThat(matrix.keySet())
                .containsExactlyInAnyOrderElementsOf(CapabilityConfigSchema.CAPABILITY_IDS);
    }

    @Test
    void degradationMatrixHasFourteenEntries() {
        assertThat(new CapabilityDegradation().degradationMatrix()).hasSize(14);
    }

    @Test
    void everyContractCapabilityHasANonNullLevel() {
        Map<String, CapabilityDegradation.Level> matrix = new CapabilityDegradation().degradationMatrix();

        assertThat(matrix.values()).doesNotContainNull();
    }

    @Test
    void levelEnumDeclaresTheThreeDegradationStages() {
        assertThat(CapabilityDegradation.Level.values())
                .containsExactly(
                        CapabilityDegradation.Level.FULL,
                        CapabilityDegradation.Level.REDUCED,
                        CapabilityDegradation.Level.UNAVAILABLE);
    }

    @Test
    void degradedCapabilityCanBeOverriddenByCaller() {
        CapabilityDegradation degradation = new CapabilityDegradation(Map.of("sandbox", CapabilityDegradation.Level.UNAVAILABLE));

        assertThat(degradation.degradationMatrix())
                .containsEntry("sandbox", CapabilityDegradation.Level.UNAVAILABLE);
        assertThat(degradation.degradationMatrix())
                .containsEntry("memory.shortterm", CapabilityDegradation.Level.FULL);
    }

    @Test
    void unknownCapabilityIdentifierIsRejected() {
        CapabilityDegradation degradation = new CapabilityDegradation(Map.of("not.a.capability", CapabilityDegradation.Level.FULL));

        assertThat(degradation.degradationMatrix()).doesNotContainKey("not.a.capability");
    }
}
